// UC-45: каталог -> курс -> материал -> отметка "прочетено", с прагове по SLA.md.
//
// Изисква backend, стартиран с SPRING_PROFILES_ACTIVE=demo (виж DemoDataSeeder), за да
// съществуват предвидими демо курсове. По подразбиране използва DEMO-CLOUD-2026W
// (externalCourseOfferingId=101), записан за преподавателя профил "student1" от
// AuthController#issueTestToken, за да премине проверката за записване (checkStudentCourseAccess).
//
// Пускане:
//   docker run --rm --add-host=host.docker.internal:host-gateway \
//     -e BASE_URL=http://host.docker.internal:8080 \
//     -v "$(pwd)/k6:/scripts" grafana/k6:latest run /scripts/scenarios/catalog-course-material-read.js
// или просто: bash scripts/run-k6-scenario.sh (вдига стека, изчаква health, пуска сценария).

import http from 'k6/http';
import { check, fail } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const COURSE_CODE = __ENV.COURSE_CODE || 'DEMO-CLOUD-2026W';
const STUDENT_PROFILE = __ENV.STUDENT_PROFILE || 'student1';
// UC-47: re-measurement after fixes uses a heavier PEAK_VUS/RAMP_UP/HOLD/RAMP_DOWN to actually
// exercise the limits found in the first run; defaults stay UC-45's original moderate profile.
const PEAK_VUS = Number(__ENV.PEAK_VUS || 50);
const RAMP_UP = __ENV.RAMP_UP || '20s';
const HOLD = __ENV.HOLD || '40s';
const RAMP_DOWN = __ENV.RAMP_DOWN || '10s';

export const options = {
  scenarios: {
    // Симулира сутрешен пик (08:15/10:15/14:15 от SLA.md) - кратко качване и обратно,
    // не непрекъснато натоварване.
    morning_peak: {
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
    // "Успешни заявки > 99.5%" (SLA.md §2)
    http_req_failed: ['rate<0.005'],
    // "Зареждане на модул" p95 < 1s (SLA.md §2) - прилагаме го към всяка от четирите стъпки.
    'http_req_duration{step:catalog}': ['p(95)<1000'],
    'http_req_duration{step:course_detail}': ['p(95)<1000'],
    'http_req_duration{step:lesson_materials}': ['p(95)<1000'],
    'http_req_duration{step:material_detail}': ['p(95)<1000'],
    'http_req_duration{step:mark_read}': ['p(95)<1000'],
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
  // 1. Каталог (публичен, кеширан - UC-43/UC-22)
  const catalogRes = http.get(`${BASE_URL}/api/v1/courses?size=50`, {
    tags: { step: 'catalog' },
  });
  check(catalogRes, { 'catalog: 200 OK': (r) => r.status === 200 });

  const courses = catalogRes.json('content') || [];
  const course = courses.find((c) => c.code === COURSE_CODE);
  if (!course) {
    fail(`Demo course "${COURSE_CODE}" not found in catalog - is the backend running with SPRING_PROFILES_ACTIVE=demo?`);
  }

  // 2. Детайли на курса (модули + занятия)
  const courseDetailRes = http.get(`${BASE_URL}/api/v1/courses/${course.id}`, {
    tags: { step: 'course_detail' },
  });
  check(courseDetailRes, { 'course detail: 200 OK': (r) => r.status === 200 });

  const modules = courseDetailRes.json('modules') || [];
  const firstLesson = modules.flatMap((m) => m.lessons || [])[0];
  if (!firstLesson) {
    fail(`Course "${COURSE_CODE}" has no lessons to walk - check the demo seed data.`);
  }

  // 3. Материали в занятието
  const lessonMaterialsRes = http.get(`${BASE_URL}/api/v1/lessons/${firstLesson.id}/materials`, {
    tags: { step: 'lesson_materials' },
  });
  check(lessonMaterialsRes, { 'lesson materials: 200 OK': (r) => r.status === 200 });

  const materials = lessonMaterialsRes.json() || [];
  const material = materials[0];
  if (!material) {
    fail(`Lesson "${firstLesson.id}" has no materials - check the demo seed data.`);
  }

  // 4. Детайли на материала
  const materialDetailRes = http.get(`${BASE_URL}/api/v1/materials/${material.id}`, {
    tags: { step: 'material_detail' },
  });
  check(materialDetailRes, { 'material detail: 200 OK': (r) => r.status === 200 });

  // 5. Отметка "прочетено" (изисква автентикация - студентски токен от setup())
  const markReadRes = http.put(`${BASE_URL}/api/v1/materials/${material.id}/read`, null, {
    headers: { Authorization: `Bearer ${data.token}` },
    tags: { step: 'mark_read' },
  });
  check(markReadRes, { 'mark read: 200 OK': (r) => r.status === 200 });
}
