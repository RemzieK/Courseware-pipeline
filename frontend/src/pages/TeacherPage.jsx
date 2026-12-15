
import { useCallback, useEffect, useMemo, useState } from "react";
import api from "../services/api";
import { useAuth } from "../context/AuthContext";
import { uploadFileToSignedUrl } from "../services/storageUpload";

const MAX_FILE_SIZE = 100 * 1024 * 1024;

function getErrorMessage(error) {
  return (
    error?.response?.data?.message ||
    error?.response?.data?.detail ||
    error?.message ||
    "Възникна неочаквана грешка."
  );
}

function getList(data) {
  if (Array.isArray(data)) return data;
  if (Array.isArray(data?.content)) return data.content;
  if (Array.isArray(data?.items)) return data.items;
  return [];
}

function TeacherPage() {
  const { user } = useAuth();

  const [courses, setCourses] = useState([]);
  const [selectedCourseId, setSelectedCourseId] = useState("");
  const [courseDetails, setCourseDetails] = useState(null);

  const [loadingCourses, setLoadingCourses] = useState(true);
  const [loadingDetails, setLoadingDetails] = useState(false);
  const [saving, setSaving] = useState(false);

  const [error, setError] = useState("");
  const [success, setSuccess] = useState("");

  const [courseForm, setCourseForm] = useState({
    code: "",
    title: "",
    discipline: "",
    semester: "",
    description: "",
  });

  const [moduleForm, setModuleForm] = useState({
    title: "",
    description: "",
    orderIndex: "",
  });

  const [lessonForm, setLessonForm] = useState({
    moduleId: "",
    title: "",
    description: "",
    orderIndex: "",
  });

  const [selectedFile, setSelectedFile] = useState(null);
  const [selectedLessonId, setSelectedLessonId] = useState("");
  const [uploadProgress, setUploadProgress] = useState(0);
  const [uploading, setUploading] = useState(false);

  const modules = useMemo(
    () => courseDetails?.modules || [],
    [courseDetails]
  );

  const lessons = useMemo(
    () =>
      modules.flatMap((module) =>
        (module.lessons || []).map((lesson) => ({
          ...lesson,
          moduleTitle: module.title,
        }))
      ),
    [modules]
  );

  const loadCourses = useCallback(async (preferredId) => {
    setLoadingCourses(true);
    setError("");

    try {
      const response = await api.get("/courses", {
        params: { page: 0, size: 100 },
      });

      const items = getList(response.data);
      setCourses(items);

      const nextId = preferredId || items[0]?.id || "";

      if (nextId && items.some((course) => course.id === nextId)) {
        setSelectedCourseId(nextId);
      } else {
        setSelectedCourseId("");
        setCourseDetails(null);
      }
    } catch (requestError) {
      setError(
        `Неуспешно зареждане на курсовете: ${getErrorMessage(requestError)}`
      );
    } finally {
      setLoadingCourses(false);
    }
  }, []);

  const loadCourseDetails = useCallback(async (courseId) => {
    if (!courseId) {
      setCourseDetails(null);
      return;
    }

    setLoadingDetails(true);
    setError("");

    try {
      const response = await api.get(`/courses/${courseId}`);
      setCourseDetails(response.data);
    } catch (requestError) {
      setCourseDetails(null);
      setError(
        `Неуспешно зареждане на курса: ${getErrorMessage(requestError)}`
      );
    } finally {
      setLoadingDetails(false);
    }
  }, []);

  useEffect(() => {
    loadCourses();
  }, [loadCourses]);

  useEffect(() => {
    if (selectedCourseId) {
      loadCourseDetails(selectedCourseId);
    } else {
      setCourseDetails(null);
    }
  }, [selectedCourseId, loadCourseDetails]);

  function updateCourseField(event) {
    const { name, value } = event.target;
    setCourseForm((current) => ({ ...current, [name]: value }));
  }

  function updateModuleField(event) {
    const { name, value } = event.target;
    setModuleForm((current) => ({ ...current, [name]: value }));
  }

  function updateLessonField(event) {
    const { name, value } = event.target;
    setLessonForm((current) => ({ ...current, [name]: value }));
  }

  async function handleCreateCourse(event) {
    event.preventDefault();
    setError("");
    setSuccess("");
    setSaving(true);

    try {
      const payload = {
        code: courseForm.code.trim(),
        title: courseForm.title.trim(),
        discipline: courseForm.discipline.trim(),
        semester: courseForm.semester.trim(),
        description: courseForm.description.trim() || null,
      };

      const response = await api.post("/courses", payload);
      const createdCourse = response.data;

      setCourseForm({
        code: "",
        title: "",
        discipline: "",
        semester: "",
        description: "",
      });

      setSuccess("Курсът беше създаден успешно.");
      await loadCourses(createdCourse?.id);
    } catch (requestError) {
      setError(
        `Неуспешно създаване на курс: ${getErrorMessage(requestError)}`
      );
    } finally {
      setSaving(false);
    }
  }

  async function handleCreateModule(event) {
    event.preventDefault();

    if (!selectedCourseId) {
      setError("Първо избери курс.");
      return;
    }

    setError("");
    setSuccess("");
    setSaving(true);

    try {
      const payload = {
        title: moduleForm.title.trim(),
        description: moduleForm.description.trim() || null,
        orderIndex:
          moduleForm.orderIndex === ""
            ? null
            : Number(moduleForm.orderIndex),
      };

      await api.post(
        `/courses/${selectedCourseId}/modules`,
        payload
      );

      setModuleForm({
        title: "",
        description: "",
        orderIndex: "",
      });

      setSuccess("Модулът беше добавен успешно.");
      await loadCourseDetails(selectedCourseId);
    } catch (requestError) {
      setError(
        `Неуспешно създаване на модул: ${getErrorMessage(requestError)}`
      );
    } finally {
      setSaving(false);
    }
  }

  async function handleCreateLesson(event) {
    event.preventDefault();

    if (!lessonForm.moduleId) {
      setError("Избери модул, към който да добавиш занятието.");
      return;
    }

    setError("");
    setSuccess("");
    setSaving(true);

    try {
      const payload = {
        title: lessonForm.title.trim(),
        description: lessonForm.description.trim() || null,
        orderIndex:
          lessonForm.orderIndex === ""
            ? null
            : Number(lessonForm.orderIndex),
      };

      await api.post(
        `/modules/${lessonForm.moduleId}/lessons`,
        payload
      );

      setLessonForm({
        moduleId: lessonForm.moduleId,
        title: "",
        description: "",
        orderIndex: "",
      });

      setSuccess("Занятието беше добавено успешно.");
      await loadCourseDetails(selectedCourseId);
    } catch (requestError) {
      setError(
        `Неуспешно създаване на занятие: ${getErrorMessage(requestError)}`
      );
    } finally {
      setSaving(false);
    }
  }

  function handleFileChange(event) {
    const file = event.target.files?.[0] || null;

    setError("");
    setSuccess("");
    setUploadProgress(0);

    if (!file) {
      setSelectedFile(null);
      return;
    }

    if (file.size > MAX_FILE_SIZE) {
      setSelectedFile(null);
      event.target.value = "";
      setError("Файлът надвишава ограничението от 100 MB.");
      return;
    }

    setSelectedFile(file);
  }

  function getMaterialType(file) {
    const name = file.name.toLowerCase();
    if (file.type.startsWith("video/") || name.endsWith(".mp4")) {
      return "VIDEO_LINK";
    }
    if (name.endsWith(".ppt") || name.endsWith(".pptx")) {
      return "PRESENTATION";
    }
    return "NOTES";
  }

  function getMimeType(file) {
    if (file.type) return file.type;

    const extension = file.name.split(".").pop()?.toLowerCase();
    const mimeTypes = {
      pdf: "application/pdf",
      ppt: "application/vnd.ms-powerpoint",
      pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
      doc: "application/msword",
      docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      mp4: "video/mp4",
      png: "image/png",
      jpg: "image/jpeg",
      jpeg: "image/jpeg",
    };

    return mimeTypes[extension] || "application/octet-stream";
  }

  async function handleSignedUpload() {
    if (!selectedLessonId) {
      setError("Първо избери занятие.");
      return;
    }
    if (!selectedFile) {
      setError("Първо избери файл.");
      return;
    }

    setError("");
    setSuccess("");
    setUploading(true);
    setUploadProgress(0);

    try {
      const mimeType = getMimeType(selectedFile);
      const materialResponse = await api.post(
        `/lessons/${selectedLessonId}/materials`,
        {
          type: getMaterialType(selectedFile),
          title: selectedFile.name,
          description: null,
          tags: [],
          hidden: false,
          visibilityStatus: "DRAFT",
          publishAt: null,
          fileUrl: null,
          fileName: selectedFile.name,
          mimeType,
          fileSizeBytes: selectedFile.size,
          fileHash: null,
        }
      );

      const materialId = materialResponse.data.id;
      if (!materialId) {
        throw new Error("Сървърът не върна идентификатор на материала.");
      }

      const uploadUrlResponse = await api.post(
        `/materials/${materialId}/upload-url`,
        {
          fileName: selectedFile.name,
          mimeType,
          fileSizeBytes: selectedFile.size,
        }
      );

      await uploadFileToSignedUrl(
        selectedFile,
        uploadUrlResponse.data.uploadUrl,
        setUploadProgress,
        { "Content-Type": mimeType }
      );

      await api.post(
        `/materials/${materialId}/complete-upload`,
        {
          objectKey: uploadUrlResponse.data.objectKey,
          fileName: selectedFile.name,
          mimeType,
        }
      );

      await api.patch(`/materials/${materialId}`, {
        hidden: false,
        visibilityStatus: "PUBLISHED",
        publishAt: null,
      });

      setUploadProgress(100);
      setSuccess("Файлът беше качен и потвърден успешно.");
      setSelectedFile(null);
      await loadCourseDetails(selectedCourseId);
    } catch (requestError) {
      setError(`Неуспешно качване: ${getErrorMessage(requestError)}`);
    } finally {
      setUploading(false);
    }
  }

  const canManage =
    user?.role === "TEACHER" || user?.role === "ADMIN";

  if (!canManage) {
    return (
      <section className="page teacher-page">
        <div className="teacher-notice">
          Нямаш права за достъп до преподавателския панел.
        </div>
      </section>
    );
  }

  return (
    <section className="page teacher-page">
      <div className="teacher-heading">
        <div>
          <p className="teacher-eyebrow">UNICLOUD</p>
          <h1>Преподавателски панел</h1>
          <p className="teacher-subtitle">
            Създавай курсове, организирай учебното съдържание и подготвяй материали.
          </p>
        </div>

        <button
          type="button"
          className="teacher-secondary-button"
          onClick={() => loadCourses(selectedCourseId)}
          disabled={loadingCourses}
        >
          {loadingCourses ? "Зареждане..." : "Обнови"}
        </button>
      </div>

      {error && (
        <div className="teacher-alert teacher-alert-error" role="alert">
          {error}
        </div>
      )}

      {success && (
        <div className="teacher-alert teacher-alert-success" role="status">
          {success}
        </div>
      )}

      <div className="teacher-grid">
        {/* Създаване на курс */}
        <section className="teacher-card">
          <div className="teacher-card-heading">
            <span className="teacher-step">01</span>
            <div>
              <h2>Създай курс</h2>
              <p>Основна информация за новата дисциплина.</p>
            </div>
          </div>

          <form onSubmit={handleCreateCourse} className="teacher-form">
            <label>
              Код на курса *
              <input
                name="code"
                value={courseForm.code}
                onChange={updateCourseField}
                maxLength={30}
                placeholder="CS-101"
                required
              />
            </label>

            <label>
              Заглавие *
              <input
                name="title"
                value={courseForm.title}
                onChange={updateCourseField}
                maxLength={200}
                placeholder="Въведение в програмирането"
                required
              />
            </label>

            <label>
              Дисциплина *
              <input
                name="discipline"
                value={courseForm.discipline}
                onChange={updateCourseField}
                maxLength={100}
                placeholder="Информатика"
                required
              />
            </label>

            <label>
              Семестър *
              <input
                name="semester"
                value={courseForm.semester}
                onChange={updateCourseField}
                maxLength={20}
                placeholder="2026-Есен"
                required
              />
            </label>

            <label>
              Описание
              <textarea
                name="description"
                value={courseForm.description}
                onChange={updateCourseField}
                rows={3}
                placeholder="Кратко описание на курса..."
              />
            </label>

            <button className="teacher-primary-button" disabled={saving}>
              {saving ? "Запазване..." : "Създай курс"}
            </button>
          </form>
        </section>

        {/* Създаване на модул */}
        <section className="teacher-card">
          <div className="teacher-card-heading">
            <span className="teacher-step">02</span>
            <div>
              <h2>Добави модул</h2>
              <p>Организирай курса по седмици или теми.</p>
            </div>
          </div>

          <form onSubmit={handleCreateModule} className="teacher-form">
            <label>
              Избери курс *
              <select
                value={selectedCourseId}
                onChange={(event) =>
                  setSelectedCourseId(event.target.value)
                }
                required
              >
                <option value="">Избери курс...</option>
                {courses.map((course) => (
                  <option key={course.id} value={course.id}>
                    {course.code} — {course.title}
                  </option>
                ))}
              </select>
            </label>

            <label>
              Заглавие на модула *
              <input
                name="title"
                value={moduleForm.title}
                onChange={updateModuleField}
                maxLength={200}
                placeholder="Седмица 1 – Въведение"
                required
              />
            </label>

            <label>
              Описание
              <textarea
                name="description"
                value={moduleForm.description}
                onChange={updateModuleField}
                rows={3}
                placeholder="Описание на темите..."
              />
            </label>

            <label>
              Поредност
              <input
                type="number"
                name="orderIndex"
                min="0"
                value={moduleForm.orderIndex}
                onChange={updateModuleField}
                placeholder="Автоматично"
              />
            </label>

            <button
              className="teacher-primary-button"
              disabled={saving || !selectedCourseId}
            >
              {saving ? "Запазване..." : "Добави модул"}
            </button>
          </form>
        </section>

        {/* Създаване на занятие */}
        <section className="teacher-card">
          <div className="teacher-card-heading">
            <span className="teacher-step">03</span>
            <div>
              <h2>Добави занятие</h2>
              <p>Добави лекция или упражнение към избран модул.</p>
            </div>
          </div>

          <form onSubmit={handleCreateLesson} className="teacher-form">
            <label>
              Модул *
              <select
                name="moduleId"
                value={lessonForm.moduleId}
                onChange={updateLessonField}
                required
              >
                <option value="">Избери модул...</option>
                {modules.map((module) => (
                  <option key={module.id} value={module.id}>
                    {module.title}
                  </option>
                ))}
              </select>
            </label>

            <label>
              Заглавие на занятието *
              <input
                name="title"
                value={lessonForm.title}
                onChange={updateLessonField}
                maxLength={200}
                placeholder="Лекция 1 – Основни понятия"
                required
              />
            </label>

            <label>
              Описание
              <textarea
                name="description"
                value={lessonForm.description}
                onChange={updateLessonField}
                rows={3}
                placeholder="Описание на занятието..."
              />
            </label>

            <label>
              Поредност
              <input
                type="number"
                name="orderIndex"
                min="0"
                value={lessonForm.orderIndex}
                onChange={updateLessonField}
                placeholder="Автоматично"
              />
            </label>

            <button
              className="teacher-primary-button"
              disabled={saving || modules.length === 0}
            >
              {saving ? "Запазване..." : "Добави занятие"}
            </button>
          </form>
        </section>

        {/* Подготовка за качване */}
        <section className="teacher-card teacher-upload-card">
          <div className="teacher-card-heading">
            <span className="teacher-step">04</span>
            <div>
              <h2>Качи учебен файл</h2>
              <p>Подготовка за директно качване към storage.</p>
            </div>
          </div>

          <div className="teacher-form">
            <label>
              Занятие
              <select
                value={selectedLessonId}
                onChange={(event) =>
                  setSelectedLessonId(event.target.value)
                }
                disabled={lessons.length === 0}
              >
                <option value="">Избери занятие...</option>
                {lessons.map((lesson) => (
                  <option key={lesson.id} value={lesson.id}>
                    {lesson.moduleTitle} — {lesson.title}
                  </option>
                ))}
              </select>
            </label>

            <label className="teacher-file-picker">
              <span>Избери файл (до 100 MB)</span>
              <input
                type="file"
                onChange={handleFileChange}
                disabled={!selectedLessonId}
              />
            </label>

            {selectedFile && (
              <div className="teacher-file-info">
                <strong>{selectedFile.name}</strong>
                <span>
                  {(selectedFile.size / (1024 * 1024)).toFixed(2)} MB
                </span>
              </div>
            )}

            <div
              className="teacher-upload-progress"
              aria-label="Прогрес на качване"
            >
              <div className="teacher-upload-progress-track">
                <div
                  className="teacher-upload-progress-fill"
                  style={{ width: `${uploadProgress}%` }}
                />
              </div>
              <span>{uploadProgress}%</span>
            </div>

            <button
              type="button"
              className="teacher-primary-button"
              onClick={handleSignedUpload}
              disabled={!selectedLessonId || !selectedFile || uploading}
            >
              {uploading ? "Качване..." : "Качи директно"}
            </button>
          </div>
        </section>
      </div>

      {/* Преглед на структурата на курса */}
      <section className="teacher-card teacher-course-overview">
        <div className="teacher-card-heading">
          <div>
            <h2>Съдържание на избрания курс</h2>
            <p>
              {courseDetails?.title ||
                "Избери курс, за да видиш модулите и занятията."}
            </p>
          </div>
        </div>

        {loadingCourses || loadingDetails ? (
          <p className="teacher-muted">Зареждане на съдържанието...</p>
        ) : !selectedCourseId ? (
          <p className="teacher-muted">Все още няма избран курс.</p>
        ) : modules.length === 0 ? (
          <p className="teacher-muted">
            В този курс все още няма добавени модули.
          </p>
        ) : (
          <div className="teacher-module-list">
            {modules.map((module) => (
              <article className="teacher-module-item" key={module.id}>
                <div>
                  <h3>{module.title}</h3>
                  {module.description && <p>{module.description}</p>}
                </div>

                <span className="teacher-count">
                  {(module.lessons || []).length} занятия
                </span>

                {(module.lessons || []).length > 0 && (
                  <ul>
                    {module.lessons.map((lesson) => (
                      <li key={lesson.id}>{lesson.title}</li>
                    ))}
                  </ul>
                )}
              </article>
            ))}
          </div>
        )}
      </section>
    </section>
  );
}

export default TeacherPage;
