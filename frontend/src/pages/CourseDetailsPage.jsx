
import { useEffect, useRef, useState } from "react";
import { Link, useParams } from "react-router-dom";
import api from "../services/api";
import MaterialCreateForm from "../components/materials/MaterialCreateForm";
import { useAuth } from "../context/AuthContext";

function getMaterialStatus(material) {
  const value =
    material?.processingStatus ??
    material?.publicationStatus ??
    material?.lifecycleStatus ??
    material?.status;

  return value ? String(value).toUpperCase() : null;
}

function getStatusLabel(status) {
  const labels = {
    UPLOADED: "Качен",
    PROCESSING: "Обработва се",
    PUBLISHED: "Публикуван",
    REJECTED: "Отхвърлен",
  };

  return labels[status] || status || "Няма информация";
}

function getStatusClass(status) {
  const classes = {
    UPLOADED: "status-uploaded",
    PROCESSING: "status-processing",
    PUBLISHED: "status-published",
    REJECTED: "status-rejected",
  };

  return classes[status] || "status-unknown";
}

function getVisibilityStatus(material) {
  if (material?.visibilityStatus) {
    return String(material.visibilityStatus).toUpperCase();
  }
  return material?.hidden ? "DRAFT" : "PUBLISHED";
}

function getVisibilityLabel(status) {
  return {
    DRAFT: "Чернова",
    SCHEDULED: "Планиран",
    PUBLISHED: "Публикуван",
  }[status] || "Няма информация";
}

function getVisibilityClass(status) {
  return {
    DRAFT: "status-draft",
    SCHEDULED: "status-scheduled",
    PUBLISHED: "status-published",
  }[status] || "status-unknown";
}

function getRejectionMessage(material) {
  return (
    material?.rejectionReason ||
    material?.processingError ||
    material?.rejectionMessage ||
    material?.errorMessage ||
    ""
  );
}

async function loadLessonMaterials(modules, signal) {
  return Promise.all(
    (modules || []).map(async (module) => {
      const lessons = await Promise.all(
        (module.lessons || []).map(async (lesson) => {
          try {
            const response = await api.get(
              `/lessons/${lesson.id}/materials`,
              { signal, params: { _: Date.now() }, timeout: 3000 }
            );

            return {
              ...lesson,
              materials: Array.isArray(response.data)
                ? response.data
                : response.data?.content || [],
              materialsLoadError: false,
            };
          } catch (error) {
            if (error.code === "ERR_CANCELED") {
              throw error;
            }

            return {
              ...lesson,
              materials: lesson.materials || [],
              materialsLoadError: true,
            };
          }
        })
      );

      return {
        ...module,
        lessons,
      };
    })
  );
}

function CourseDetailsPage() {
  const { courseId } = useParams();
  const { user } = useAuth();

  const role = String(user?.role || "").toUpperCase();
  const canManageMaterials = role === "TEACHER" || role === "ADMIN";

  const [course, setCourse] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [activeLessonId, setActiveLessonId] = useState(null);

  const pollingRef = useRef(false);

  useEffect(() => {
    const controller = new AbortController();
    let active = true;

    async function loadCourse() {
      try {
        setLoading(true);
        setError("");

        const response = await api.get(`/courses/${courseId}`, {
          signal: controller.signal,
        });

        const courseData = response.data;
        const modules = await loadLessonMaterials(
          courseData.modules || [],
          controller.signal
        );

        if (active) {
          setCourse({
            ...courseData,
            modules,
          });
        }
      } catch (err) {
        if (err.code !== "ERR_CANCELED" && active) {
          const status = err.response?.status;
          const message = err.response?.data?.message;

          if (status === 403) {
            setError(
              message?.includes("записан")
                ? "Не сте записани в този курс."
                : "Нямате достъп до този курс."
            );
          } else {
            setError(
              message || "Данните за курса не могат да бъдат заредени."
            );
          }
        }
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    }

    async function refreshMaterials() {
      if (pollingRef.current || !active) return;

      pollingRef.current = true;

      try {
        const currentCourse = await api.get(`/courses/${courseId}`, {
          signal: controller.signal,
        });

        const modules = await loadLessonMaterials(
          currentCourse.data.modules || [],
          controller.signal
        );

        if (active) {
          setCourse((current) => ({
            ...(current || currentCourse.data),
            modules,
          }));
        }
      } catch (err) {
        if (err.code !== "ERR_CANCELED") {
          // При временна грешка запазваме последните заредени данни.
        }
      } finally {
        pollingRef.current = false;
      }
    }

    loadCourse();

    const intervalId = window.setInterval(refreshMaterials, 5000);

    return () => {
      active = false;
      window.clearInterval(intervalId);
      controller.abort();
    };
  }, [courseId]);

  function handleMaterialCreated(lessonId, material) {
    setCourse((currentCourse) => ({
      ...currentCourse,
      modules: currentCourse.modules.map((module) => ({
        ...module,
        lessons: module.lessons.map((lesson) =>
          lesson.id === lessonId
            ? {
                ...lesson,
                materials: [...(lesson.materials || []), material],
              }
            : lesson
        ),
      })),
    }));

    setActiveLessonId(null);
  }

  if (loading) {
    return (
      <section className="page">
        <p>Зареждане на курса...</p>
      </section>
    );
  }

  if (error || !course) {
    return (
      <section className="page">
        <h1>Курсът не е намерен</h1>
        <p role="alert">{error || "Няма данни за този курс."}</p>
        <Link to="/catalog">Обратно към каталога</Link>
      </section>
    );
  }

  return (
    <section className="page">
      <Link to="/catalog">← Обратно към каталога</Link>

      <h1 style={{ marginTop: "16px" }}>{course.title}</h1>

      {course.description && <p>{course.description}</p>}

      <div className="card">
        <dl>
          <dt>Код на курса</dt>
          <dd>{course.code}</dd>

          <dt>Дисциплина</dt>
          <dd>{course.discipline || "Не е посочена"}</dd>

          <dt>Преподавател</dt>
          <dd>{course.teacherName || "Не е посочен"}</dd>

          <dt>Семестър</dt>
          <dd>{course.semester || "Не е посочен"}</dd>

          <dt>Брой модули</dt>
          <dd>{course.modules?.length ?? 0}</dd>
        </dl>
      </div>

      <h2>Модули и учебни материали</h2>

      {course.modules?.length ? (
        <div className="module-list">
          {course.modules.map((module) => (
            <article className="module-item" key={module.id}>
              <span className="badge">
                Модул {(module.orderIndex ?? 0) + 1}
              </span>

              <h3>{module.title}</h3>

              {module.description && <p>{module.description}</p>}

              {module.lessons?.length ? (
                module.lessons.map((lesson) => {
                  const materials = lesson.materials || [];

                  const visibleMaterials = canManageMaterials
                    ? materials
                    : materials.filter((material) => {
                        const status = getMaterialStatus(material);

                        // Материали без статус са legacy материали.
                        // При наличие на lifecycle статус се показват
                        // на студентите само PUBLISHED.
                        return !status || status === "PUBLISHED";
                      });

                  return (
                    <div className="lesson-item" key={lesson.id}>
                      <h4>{lesson.title}</h4>

                      {lesson.description && <p>{lesson.description}</p>}

                      {lesson.materialsLoadError && (
                        <p role="alert">
                          Материалите за това занятие не могат да бъдат заредени.
                        </p>
                      )}

                      {visibleMaterials.length > 0 ? (
                        <ul className="material-list">
                          {visibleMaterials.map((material) => {
                            const status = getMaterialStatus(material);
                            const visibilityStatus =
                              getVisibilityStatus(material);
                            const rejectionMessage =
                              getRejectionMessage(material);

                            return (
                              <li key={material.id}>
                                <div className="course-material-row">
                                  <Link
                                    to={`/materials/${material.id}`}
                                    state={{ courseId: course.id }}
                                  >
                                    {material.title}
                                  </Link>

                                  <span className="muted">
                                    {" "}— {material.type}
                                  </span>

                                  {canManageMaterials && (
                                    <>
                                      <span
                                        className={`material-status-badge ${getVisibilityClass(visibilityStatus)}`}
                                      >
                                        {getVisibilityLabel(visibilityStatus)}
                                      </span>
                                      {visibilityStatus === "SCHEDULED" &&
                                        material.publishAt && (
                                          <span className="muted">
                                            {new Date(
                                              material.publishAt
                                            ).toLocaleString("bg-BG")}
                                          </span>
                                        )}
                                      <span
                                        className={`material-status-badge ${getStatusClass(status)}`}
                                      >
                                        {getStatusLabel(status)}
                                      </span>
                                    </>
                                  )}
                                </div>

                                {canManageMaterials &&
                                  status === "REJECTED" &&
                                  rejectionMessage && (
                                    <p className="material-rejection-message">
                                      Причина: {rejectionMessage}
                                    </p>
                                  )}
                              </li>
                            );
                          })}
                        </ul>
                      ) : (
                        <p className="muted">
                          {canManageMaterials
                            ? "Няма добавени материали."
                            : "Няма публикувани материали."}
                        </p>
                      )}

                      {canManageMaterials && (
                        <>
                          <button
                            type="button"
                            className="secondary-button"
                            onClick={() =>
                              setActiveLessonId(
                                activeLessonId === lesson.id
                                  ? null
                                  : lesson.id
                              )
                            }
                          >
                            {activeLessonId === lesson.id
                              ? "Затвори формата"
                              : "Добави материал"}
                          </button>

                          {activeLessonId === lesson.id && (
                            <MaterialCreateForm
                              lessonId={lesson.id}
                              courseId={course.id}
                              onCreated={(material) =>
                                handleMaterialCreated(lesson.id, material)
                              }
                              onCancel={() => setActiveLessonId(null)}
                            />
                          )}
                        </>
                      )}
                    </div>
                  );
                })
              ) : (
                <p className="muted">Няма добавени занятия.</p>
              )}
            </article>
          ))}
        </div>
      ) : (
        <p>В този курс все още няма добавени модули.</p>
      )}
    </section>
  );
}

export default CourseDetailsPage;
