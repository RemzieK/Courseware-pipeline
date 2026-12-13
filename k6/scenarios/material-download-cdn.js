// UC-78: "k6 тест за теглене на материали през CDN" - many virtual students repeatedly
// downloading the SAME published material's file (same URL every time), the exact traffic
// shape UC-57's CDN caching targets ("второ теглене ... cf-cache-status: HIT и не стига до
// backend-а"). Measures response time and, when a real CDN is in front (cf-cache-status is
// only present behind an actual Cloudflare edge, never when hitting the stack directly),
// tallies the hit/miss split via a custom k6 Rate metric.
//
// Resolves the material ONCE in setup() (same demo course/lesson as UC-45's scenario), then
// every iteration just re-downloads that one file - unlike UC-45's walk, which exercises a
// different step each time.
//
// Running: bash scripts/run-material-cdn-scenario.sh (brings the stack up, waits for health,
// runs this scenario, tears the stack down). Results go in docs/LOAD_TEST_REPORT.md.

import http from 'k6/http';
import { check, fail } from 'k6';
import { Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const COURSE_CODE = __ENV.COURSE_CODE || 'DEMO-CLOUD-2026W';
const PEAK_VUS = Number(__ENV.PEAK_VUS || 50);
const RAMP_UP = __ENV.RAMP_UP || '20s';
const HOLD = __ENV.HOLD || '40s';
const RAMP_DOWN = __ENV.RAMP_DOWN || '10s';

// Custom metric: fraction of downloads Cloudflare answered from its edge cache (cf-cache-status
// HIT or STALE) rather than forwarding to our origin. Stays empty/0 with no real CDN in front -
// see the "Граници" note this scenario's results get recorded under in LOAD_TEST_REPORT.md.
export const cdnHitRate = new Rate('cdn_hit_rate');

export const options = {
  scenarios: {
    repeated_download: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: RAMP_UP, target: PEAK_VUS },
        { duration: HOLD, target: PEAK_VUS },
        { duration: RAMP_DOWN, target: 0 },
      ],
      gracefulRampDown: '5s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.005'],
    'http_req_duration{step:download}': ['p(95)<1000'],
  },
};

export function setup() {
  const catalogRes = http.get(`${BASE_URL}/api/v1/courses?size=50`);
  if (catalogRes.status !== 200) {
    fail(`Could not load the catalog (status ${catalogRes.status}): ${catalogRes.body}`);
  }
  const courses = catalogRes.json('content') || [];
  const course = courses.find((c) => c.code === COURSE_CODE);
  if (!course) {
    fail(`Demo course "${COURSE_CODE}" not found in catalog - is the backend running with SPRING_PROFILES_ACTIVE=demo?`);
  }

  const courseDetailRes = http.get(`${BASE_URL}/api/v1/courses/${course.id}`);
  const modules = courseDetailRes.json('modules') || [];
  const firstLesson = modules.flatMap((m) => m.lessons || [])[0];
  if (!firstLesson) {
    fail(`Course "${COURSE_CODE}" has no lessons to walk - check the demo seed data.`);
  }

  const lessonMaterialsRes = http.get(`${BASE_URL}/api/v1/lessons/${firstLesson.id}/materials`);
  const materials = lessonMaterialsRes.json() || [];
  const material = materials[0];
  if (!material) {
    fail(`Lesson "${firstLesson.id}" has no materials - check the demo seed data.`);
  }

  return { materialId: material.id };
}

export default function (data) {
  const res = http.get(`${BASE_URL}/api/v1/materials/${data.materialId}/file`, {
    tags: { step: 'download' },
    redirects: 0, // a redirect to object storage is itself a successful, fast origin answer
  });

  check(res, {
    'download: 200/302/304': (r) => [200, 302, 304].includes(r.status),
  });

  const cfCacheStatus = (res.headers['Cf-Cache-Status'] || '').toUpperCase();
  if (cfCacheStatus) {
    cdnHitRate.add(cfCacheStatus === 'HIT' || cfCacheStatus === 'STALE' ? 1 : 0);
  }
}
