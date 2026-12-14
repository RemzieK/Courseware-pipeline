
import { useEffect, useState } from "react";
import api from "../../services/api";

const MATERIAL_TYPES = [
  { value: "NOTES", label: "Конспект / записки" },
  { value: "PRESENTATION", label: "Презентация" },
  { value: "VIDEO_LINK", label: "Видео линк" },
  { value: "ASSIGNMENT", label: "Задание" },
  { value: "LITERATURE", label: "Литература" },
];

const MAX_FILE_SIZE = 50 * 1024 * 1024;
const ALLOWED_EXTENSIONS = [
  "pdf", "ppt", "pptx", "doc", "docx", "png", "jpg", "jpeg",
];

function formatBytes(bytes) {
  const size = Number(bytes);
  if (!Number.isFinite(size) || size <= 0) return "0 B";
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  if (size < 1024 * 1024 * 1024) {
    return `${(size / (1024 * 1024)).toFixed(1)} MB`;
  }
  return `${(size / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function MaterialCreateForm({ lessonId, courseId, onCreated, onCancel }) {
  const [type, setType] = useState("NOTES");
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [tags, setTags] = useState("");
  const [videoUrl, setVideoUrl] = useState("");
  const [file, setFile] = useState(null);
  const [visibilityStatus, setVisibilityStatus] = useState("PUBLISHED");
  const [publishAt, setPublishAt] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [courseQuota, setCourseQuota] = useState(null);
  const [teacherQuota, setTeacherQuota] = useState(null);
  const [quotaLoading, setQuotaLoading] = useState(true);

  useEffect(() => {
    let active = true;

    async function loadQuotas() {
      setQuotaLoading(true);

      try {
        const requests = [
          api.get(`/courses/${courseId}/quota`, { timeout: 3000 }),
          api.get("/courses/me/quota", { timeout: 3000 }),
        ];
        const [courseResponse, teacherResponse] = await Promise.all(requests);

        if (active) {
          setCourseQuota(courseResponse.data);
          setTeacherQuota(teacherResponse.data);
        }
      } catch {
        if (active) {
          setCourseQuota(null);
          setTeacherQuota(null);
        }
      } finally {
        if (active) setQuotaLoading(false);
      }
    }

    if (courseId) loadQuotas();

    return () => {
      active = false;
    };
  }, [courseId]);

  async function handleSubmit(event) {
    event.preventDefault();
    setError("");

    if (!title.trim()) {
      setError("Въведете заглавие на материала.");
      return;
    }

    if (type === "VIDEO_LINK" && !videoUrl.trim()) {
      setError("Въведете URL адрес на видеото.");
      return;
    }

    if (type !== "VIDEO_LINK" && !file) {
      setError("Изберете файл за качване.");
      return;
    }

    if (visibilityStatus === "SCHEDULED" && !publishAt) {
      setError("Изберете дата и час за планираната публикация.");
      return;
    }

    if (
      visibilityStatus === "SCHEDULED" &&
      new Date(publishAt).getTime() <= Date.now()
    ) {
      setError("Датата за публикуване трябва да е в бъдеще.");
      return;
    }

    if (file) {
      const extension = file.name.split(".").pop().toLowerCase();

      if (!ALLOWED_EXTENSIONS.includes(extension)) {
        setError("Неподдържан файлов формат.");
        return;
      }

      if (file.size > MAX_FILE_SIZE) {
        setError("Файлът не трябва да надвишава 50 MB.");
        return;
      }

      if (
        file.size >= 25 * 1024 * 1024 &&
        !window.confirm(
          `Избраният файл е голям (${formatBytes(file.size)}). Желаете ли да продължите?`
        )
      ) {
        return;
      }
    }

    const formData = new FormData();

    const request = {
      type,
      title: title.trim(),
      description: description.trim(),
      videoUrl: type === "VIDEO_LINK" ? videoUrl.trim() : null,
      tags: tags
        .split(",")
        .map((tag) => tag.trim())
        .filter(Boolean),
      visibilityStatus,
      publishAt:
        visibilityStatus === "SCHEDULED"
          ? new Date(publishAt).toISOString()
          : null,
    };

    formData.append(
      "request",
      new Blob([JSON.stringify(request)], {
        type: "application/json",
      })
    );

    if (file) {
      formData.append("file", file);
    }

    try {
      setLoading(true);

      const response = await api.post(
        `/lessons/${lessonId}/materials`,
        formData,
        {
          headers: {
            "Content-Type": "multipart/form-data",
          },
        }
      );

      onCreated?.(response.data);
    } catch (err) {
      setError(
        err.response?.data?.message ||
          "Материалът не можа да бъде качен."
      );
    } finally {
      setLoading(false);
    }
  }

  return (
    <form className="material-form" onSubmit={handleSubmit}>
      <h4>Добавяне на учебен материал</h4>

      <div className="material-quota" aria-live="polite">
        {quotaLoading ? (
          <span className="muted">Зареждане на квотата...</span>
        ) : courseQuota || teacherQuota ? (
          <>
            {courseQuota && (
              <div>
                <strong>Квота на курса:</strong>{" "}
                {formatBytes(courseQuota.usedBytes)} от{" "}
                {formatBytes(courseQuota.limitBytes)}
                <span className="muted">
                  {" "}— останали {formatBytes(courseQuota.remainingBytes)}
                </span>
              </div>
            )}
            {teacherQuota && (
              <div>
                <strong>Квота на преподавателя:</strong>{" "}
                {formatBytes(teacherQuota.usedBytes)} от{" "}
                {formatBytes(teacherQuota.limitBytes)}
                <span className="muted">
                  {" "}— останали {formatBytes(teacherQuota.remainingBytes)}
                </span>
              </div>
            )}
          </>
        ) : (
          <span className="muted">Квотата не можа да бъде заредена.</span>
        )}
      </div>

      <label>
        Тип материал
        <select
          value={type}
          onChange={(event) => {
            setType(event.target.value);
            setFile(null);
            setVideoUrl("");
          }}
        >
          {MATERIAL_TYPES.map((item) => (
            <option key={item.value} value={item.value}>
              {item.label}
            </option>
          ))}
        </select>
      </label>

      <label>
        Заглавие *
        <input
          type="text"
          value={title}
          maxLength={255}
          onChange={(event) => setTitle(event.target.value)}
          required
        />
      </label>

      <label>
        Описание
        <textarea
          value={description}
          onChange={(event) => setDescription(event.target.value)}
          rows={3}
        />
      </label>

      <label>
        Тагове (разделени със запетая)
        <input
          type="text"
          value={tags}
          onChange={(event) => setTags(event.target.value)}
          placeholder="например: Java, програмиране"
        />
      </label>

      {type === "VIDEO_LINK" ? (
        <label>
          URL адрес на видеото *
          <input
            type="url"
            value={videoUrl}
            onChange={(event) => setVideoUrl(event.target.value)}
            placeholder="https://..."
            required
          />
        </label>
      ) : (
        <label>
          Файл *
          <input
            type="file"
            accept=".pdf,.ppt,.pptx,.doc,.docx,.png,.jpg,.jpeg"
            onChange={(event) =>
              setFile(event.target.files?.[0] ?? null)
            }
            required
          />
          <small>PDF, DOC, DOCX, PPT, PPTX, PNG, JPG или JPEG. До 50 MB.</small>
          {file &&
            (file.size >= 25 * 1024 * 1024 ||
              (courseQuota &&
                file.size > courseQuota.remainingBytes) ||
              (teacherQuota &&
                file.size > teacherQuota.remainingBytes)) && (
              <p className="material-large-file-warning" role="alert">
                Голям файл или недостатъчна оставаща квота:{" "}
                {formatBytes(file.size)}.
              </p>
            )}
        </label>
      )}

      <fieldset className="material-visibility">
        <legend>Видимост</legend>
        <label>
          <select
            value={visibilityStatus}
            onChange={(event) => setVisibilityStatus(event.target.value)}
          >
            <option value="DRAFT">Чернова — скрит за студенти</option>
            <option value="PUBLISHED">Публикувай сега</option>
            <option value="SCHEDULED">Публикувай на дата</option>
          </select>
        </label>

        {visibilityStatus === "SCHEDULED" && (
          <label>
            Дата и час на публикуване *
            <input
              type="datetime-local"
              value={publishAt}
              onChange={(event) => setPublishAt(event.target.value)}
              required
            />
          </label>
        )}
      </fieldset>

      {error && <p className="material-form-error" role="alert">{error}</p>}

      <div className="material-form-actions">
        <button type="submit" disabled={loading}>
          {loading ? "Качване..." : "Качи материал"}
        </button>

        <button type="button" onClick={onCancel} disabled={loading}>
          Отказ
        </button>
      </div>
    </form>
  );
}

export default MaterialCreateForm;
