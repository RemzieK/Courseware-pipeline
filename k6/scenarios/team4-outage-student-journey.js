// UC-107: "При спрян Екип 4 студентите получават 0% грешки" - walks the same student journey
// as UC-45 (catalog -> course -> material -> read mark) while Team 4's webhook is deliberately
// unreachable (see docker-compose.team4-outage.yml). Unlike UC-45's scenario, this one asserts
// a literal 0% failure rate specifically - UC-104's bulkhead/circuit breaker and the
// transactional outbox mean a dead Team 4 must never surface as a student-facing error.
//
// Running: bash scripts/run-team4-outage-scenario.sh (brings the stack up with Team 4
// unreachable, waits for health, runs this scenario, tears the stack down).

import http from 'k6/http';
import { check, fail } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const COURSE_CODE = __ENV.COURSE_CODE || 'DEMO-CLOUD-2026W';
const STUDENT_PROFILE = __ENV.STUDENT_PROFILE || 'student1';
const PEAK_VUS = Number(__ENV.PEAK_VUS || 20);
const RAMP_UP = __ENV.RAMP_UP || '10s';
const HOLD = __ENV.HOLD || '20s';
const RAMP_DOWN = __ENV.RAMP_DOWN || '5s';

export const options = {
  scenarios: {
    team4_outage: {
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
    // UC-107 acceptance criterion, verbatim: "k6 при спрян Екип 4 - 0% грешки".
    http_req_failed: ['rate<=0'],
    'http_req_duration{step:catalog}': ['p(95)<1000'],
    'http_req_duration{step:course_detail}': ['p(95)<1000'],
    'http_req_duration{step:lesson_materials}': ['p(95)<1000'],
    'http_req_duration{step:material_detail}': ['p(95)<1000'],
    // Mark-read is the one step that writes a Team4 outbox row - still has to answer fast
    // (UC-104's own criterion: under 500 ms even with Team 4 stalled 30 s).
    'http_req_duration{step:mark_read}': ['p(95)<500'],
  },
};

export function setup() {
  const tokenRes = http.post(
    `${BASE_URL}/api/v1/auth/token`,
    JSON.stringify({ username: STUDENT_PROFILE }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  if (tokenRes.status !== 200) {
    fail(`Could not obtain a test token for "${STUDENT_PROFILE}" (status ${tokenRes.status}): ${tokenRes.body}`);
  }
  return { token: tokenRes.json('token') };
}

export default function (data) {
  const catalogRes = http.get(`${BASE_URL}/api/v1/courses?size=50`, {
    tags: { step: 'catalog' },
  });
  check(catalogRes, { 'catalog: 200 OK': (r) => r.status === 200 });

  const courses = catalogRes.json('content') || [];
  const course = courses.find((c) => c.code === COURSE_CODE);
  if (!course) {
    fail(`Demo course "${COURSE_CODE}" not found in catalog - is the backend running with SPRING_PROFILES_ACTIVE=demo?`);
  }

  const courseDetailRes = http.get(`${BASE_URL}/api/v1/courses/${course.id}`, {
    tags: { step: 'course_detail' },
  });
  check(courseDetailRes, { 'course detail: 200 OK': (r) => r.status === 200 });

  const modules = courseDetailRes.json('modules') || [];
  const firstLesson = modules.flatMap((m) => m.lessons || [])[0];
  if (!firstLesson) {
    fail(`Course "${COURSE_CODE}" has no lessons to walk - check the demo seed data.`);
  }

  const lessonMaterialsRes = http.get(`${BASE_URL}/api/v1/lessons/${firstLesson.id}/materials`, {
    tags: { step: 'lesson_materials' },
  });
  check(lessonMaterialsRes, { 'lesson materials: 200 OK': (r) => r.status === 200 });

  const materials = lessonMaterialsRes.json() || [];
  const material = materials[0];
  if (!material) {
    fail(`Lesson "${firstLesson.id}" has no materials - check the demo seed data.`);
  }

  const materialDetailRes = http.get(`${BASE_URL}/api/v1/materials/${material.id}`, {
    tags: { step: 'material_detail' },
  });
  check(materialDetailRes, { 'material detail: 200 OK': (r) => r.status === 200 });

  // Records a Team4 outbox row (UC-104) - must still answer fast and successfully with
  // Team 4 completely unreachable.
  const markReadRes = http.put(`${BASE_URL}/api/v1/materials/${material.id}/read`, null, {
    headers: { Authorization: `Bearer ${data.token}` },
    tags: { step: 'mark_read' },
  });
  check(markReadRes, { 'mark read: 200 OK': (r) => r.status === 200 });
}
