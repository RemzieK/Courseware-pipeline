
import { useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import api from "../services/api";
import { useAuth } from "../context/AuthContext";
import MaterialReadStatus from "../components/materials/MaterialReadStatus";
import { openSignedMaterialDownload } from "../services/materialDownloads";

const MAX_FILE_SIZE = 50 * 1024 * 1024;

const ALLOWED_EXTENSIONS = [
  "pdf",
  "ppt",
  "pptx",
  "doc",
  "docx",
  "png",
  "jpg",
  "jpeg",
];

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

function getRejectionMessage(material) {
  return (
    material?.rejectionReason ||
    material?.processingError ||
    material?.rejectionMessage ||
    material?.errorMessage ||
    ""
  );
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

function toDatetimeLocal(isoValue) {
  if (!isoValue) return "";
  const date = new Date(isoValue);
  if (Number.isNaN(date.getTime())) return "";
  const offset = date.getTimezoneOffset();
  return new Date(date.getTime() - offset * 60 * 1000)
    .toISOString()
    .slice(0, 16);
}

function MaterialPage() {
  const { materialId } = useParams();
  const { user } = useAuth();

  const role = String(user?.role || "").toUpperCase();
  const canManageMaterial = role === "TEACHER" || role === "ADMIN";

  const [material, setMaterial] = useState(null);
  const [versions, setVersions] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [success, setSuccess] = useState("");

  const [editing, setEditing] = useState(false);
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [tags, setTags] = useState("");
  const [videoUrl, setVideoUrl] = useState("");
  const [visibilityStatus, setVisibilityStatus] = useState("PUBLISHED");
  const [publishAt, setPublishAt] = useState("");

  const [newVersionFile, setNewVersionFile] = useState(null);
  const [saving, setSaving] = useState(false);

  async function loadMaterial(signal) {
    const [materialResponse, versionsResponse] = await Promise.all([
      api.get(`/materials/${materialId}`, { signal }),
      api.get(`/materials/${materialId}/versions`, { signal }),
    ]);

    const data = materialResponse.data;

    setMaterial(data);
    setVersions(
      Array.isArray(versionsResponse.data)
        ? versionsResponse.data
        : versionsResponse.data?.content || []
    );

    setTitle(data.title ?? "");
    setDescription(data.description ?? "");
    setTags((data.tags ?? []).join(", "));
    setVideoUrl(data.videoUrl ?? "");
    setVisibilityStatus(
      data.visibilityStatus || (data.hidden ? "DRAFT" : "PUBLISHED")
    );
    setPublishAt(toDatetimeLocal(data.publishAt));
  }

  useEffect(() => {
    const controller = new AbortController();
    let active = true;

    async function load() {
      try {
        setLoading(true);
        setError("");

        await loadMaterial(controller.signal);
      } catch (err) {
        if (err.code !== "ERR_CANCELED" && active) {
          if (err.response?.status === 403) {
            setError(
              err.response?.data?.message?.includes("записан")
                ? "Не сте записани в този курс."
                : "Нямате достъп до този материал."
            );
          } else {
            setError(
              err.response?.data?.message ||
                "Материалът не може да бъде зареден."
            );
          }
        }
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    }

    async function refreshStatus() {
      try {
        const response = await api.get(`/materials/${materialId}`, {
          signal: controller.signal,
          params: { _: Date.now() },
          timeout: 3000,
        });

        if (active) {
          const nextStatus = getMaterialStatus(response.data);
          setMaterial((current) => ({
            ...current,
            ...response.data,
          }));

          if (
            nextStatus === "PUBLISHED" ||
            nextStatus === "REJECTED"
          ) {
            window.clearInterval(intervalId);
          }
        }
      } catch (err) {
        if (err.code !== "ERR_CANCELED") {
          // Не прекъсваме страницата при временна грешка при polling.
        }
      }
    }

    load();

    const intervalId = window.setInterval(refreshStatus, 5000);

    return () => {
      active = false;
      window.clearInterval(intervalId);
      controller.abort();
    };
  }, [materialId]);

  async function handleUpdate(event) {
    event.preventDefault();
    setError("");
    setSuccess("");

    if (!title.trim()) {
      setError("Заглавието е задължително.");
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

    try {
      setSaving(true);

      const updatedData = {
        title: title.trim(),
        description: description.trim(),
        videoUrl:
          material.type === "VIDEO_LINK" ? videoUrl.trim() : null,
        tags: tags
          .split(",")
          .map((tag) => tag.trim())
          .filter(Boolean),
        hidden: visibilityStatus !== "PUBLISHED",
        visibilityStatus,
        publishAt:
          visibilityStatus === "SCHEDULED"
            ? new Date(publishAt).toISOString()
            : null,
      };

      const response = await api.patch(
        `/materials/${materialId}`,
        updatedData
      );

      setMaterial((current) => ({
        ...current,
        ...updatedData,
        ...(response.data ?? {}),
      }));

      setEditing(false);
      setSuccess("Промените са запазени.");
    } catch (err) {
      setError(
        err.response?.data?.message ||
          (err.response?.status === 403
            ? "Нямате права да редактирате този материал."
            : "Промените не можаха да бъдат запазени.")
      );
    } finally {
      setSaving(false);
    }
  }

  async function handleUploadVersion(event) {
    event.preventDefault();
    setError("");
    setSuccess("");

    if (!newVersionFile) {
      setError("Изберете файл за новата версия.");
      return;
    }

    const extension = newVersionFile.name
      .split(".")
      .pop()
      .toLowerCase();

    if (!ALLOWED_EXTENSIONS.includes(extension)) {
      setError("Неподдържан файлов формат.");
      return;
    }

    if (newVersionFile.size > MAX_FILE_SIZE) {
      setError("Файлът не трябва да надвишава 50 MB.");
      return;
    }

    const formData = new FormData();
    formData.append("file", newVersionFile);

    try {
      setSaving(true);

      await api.post(
        `/materials/${materialId}/versions`,
        formData
      );

      setNewVersionFile(null);
      await loadMaterial();

      setSuccess("Новата версия е качена успешно.");
    } catch (err) {
      setError(
        err.response?.data?.message ||
          (err.response?.status === 403
            ? "Нямате права да качвате нови версии."
            : "Новата версия не можа да бъде качена.")
      );
    } finally {
      setSaving(false);
    }
  }

  async function handleSignedDownload(version) {
    setError("");
    setSuccess("");

    try {
      await openSignedMaterialDownload(materialId, version);
    } catch (err) {
      setError(
        err.response?.data?.message ||
          "Подписаният адрес за файла не можа да бъде издаден."
      );
    }
  }

  if (loading) {
    return (
      <section className="page">
        <p>Зареждане на материала...</p>
      </section>
    );
  }

  if (error && !material) {
    return (
      <section className="page">
        <h1>Материалът не е намерен</h1>
        <p role="alert">{error}</p>
        <Link to="/catalog">Към каталога</Link>
      </section>
    );
  }

  if (!material) {
    return (
      <section className="page">
        <p>Няма данни за материала.</p>
        <Link to="/catalog">Към каталога</Link>
      </section>
    );
  }

  const processingStatus = getMaterialStatus(material);
  const rejectionMessage = getRejectionMessage(material);
  const visibilityStatusValue = getVisibilityStatus(material);

  return (
    <section className="page">
      <Link to="/catalog">← Обратно към каталога</Link>

      <div className="card material-details">
        <span className="badge">{material.type}</span>

        <h1>{material.title}</h1>

        {material.description && <p>{material.description}</p>}

        <div className="material-processing-status">
          <strong>Статус на обработката:</strong>

          <span
            className={`material-status-badge ${getStatusClass(processingStatus)}`}
          >
            {getStatusLabel(processingStatus)}
          </span>
        </div>

        {processingStatus === "REJECTED" && rejectionMessage && (
          <div className="material-rejection-message" role="alert">
            <strong>Причина за отхвърляне:</strong>
            <p>{rejectionMessage}</p>
          </div>
        )}

        {processingStatus === "PROCESSING" && (
          <p className="material-processing-message" role="status">
            Материалът се обработва. Статусът се проверява автоматично.
          </p>
        )}

        {material.courseCode && (
          <p>
            Код на курса: {material.courseCode}
          </p>
        )}

        {material.tags?.length > 0 && (
          <p>Теми: {material.tags.join(", ")}</p>
        )}

        {material.type === "VIDEO_LINK" && material.videoUrl && (
          <p>
            <a
              href={material.videoUrl}
              target="_blank"
              rel="noreferrer"
            >
              Отвори видеото
            </a>
          </p>
        )}

        {material.type !== "VIDEO_LINK" && (
          <p>
            <button
              type="button"
              className="secondary-button"
              onClick={() =>
                handleSignedDownload(material.currentVersion)
              }
            >
              Отвори текущия файл
            </button>
          </p>
        )}

        <p className="muted">
          Текуща версия: {material.currentVersion}
        </p>

        <div className="material-processing-status">
          <strong>Видимост:</strong>
          <span
            className={`material-status-badge status-${visibilityStatusValue.toLowerCase()}`}
          >
            {getVisibilityLabel(visibilityStatusValue)}
          </span>
        </div>

        {visibilityStatusValue === "SCHEDULED" && material.publishAt && (
          <p className="muted">
            Ще бъде публикуван на:{" "}
            {new Date(material.publishAt).toLocaleString("bg-BG")}
          </p>
        )}

        {canManageMaterial && (
          <>
            <button
              type="button"
              className="secondary-button"
              onClick={() => {
                setEditing(!editing);
                setError("");
                setSuccess("");
              }}
            >
              {editing
                ? "Отказ от редакция"
                : "Редактирай материала"}
            </button>

            {editing && (
              <form
                className="material-form"
                onSubmit={handleUpdate}
              >
                <h2>Редакция на материал</h2>

                <label>
                  Заглавие *
                  <input
                    value={title}
                    maxLength={255}
                    onChange={(event) =>
                      setTitle(event.target.value)
                    }
                    required
                  />
                </label>

                <label>
                  Описание
                  <textarea
                    value={description}
                    rows={3}
                    onChange={(event) =>
                      setDescription(event.target.value)
                    }
                  />
                </label>

                <label>
                  Тагове (разделени със запетая)
                  <input
                    value={tags}
                    onChange={(event) =>
                      setTags(event.target.value)
                    }
                  />
                </label>

                {material.type === "VIDEO_LINK" && (
                  <label>
                    URL адрес на видеото
                    <input
                      type="url"
                      value={videoUrl}
                      onChange={(event) =>
                        setVideoUrl(event.target.value)
                      }
                    />
                  </label>
                )}

                <fieldset className="material-visibility">
                  <legend>Видимост</legend>
                  <label>
                    <select
                      value={visibilityStatus}
                      onChange={(event) =>
                        setVisibilityStatus(event.target.value)
                      }
                    >
                      <option value="DRAFT">
                        Чернова — скрит за студенти
                      </option>
                      <option value="PUBLISHED">
                        Публикувай сега
                      </option>
                      <option value="SCHEDULED">
                        Публикувай на дата
                      </option>
                    </select>
                  </label>

                  {visibilityStatus === "SCHEDULED" && (
                    <label>
                      Дата и час на публикуване *
                      <input
                        type="datetime-local"
                        value={publishAt}
                        onChange={(event) =>
                          setPublishAt(event.target.value)
                        }
                        required
                      />
                    </label>
                  )}
                </fieldset>

                <button type="submit" disabled={saving}>
                  {saving ? "Запазване..." : "Запази промените"}
                </button>
              </form>
            )}
          </>
        )}
      </div>

      <MaterialReadStatus
        material={material}
        versions={versions}
      />

      {canManageMaterial && material.type !== "VIDEO_LINK" && (
        <div className="card material-version-section">
          <h2>Качване на нова версия</h2>

          <form
            className="material-form"
            onSubmit={handleUploadVersion}
          >
            <label>
              Избери файл
              <input
                type="file"
                accept=".pdf,.ppt,.pptx,.doc,.docx,.png,.jpg,.jpeg"
                onChange={(event) =>
                  setNewVersionFile(
                    event.target.files?.[0] ?? null
                  )
                }
                required
              />

              <small>
                PDF, DOC, DOCX, PPT, PPTX, PNG, JPG или JPEG.
                До 50 MB.
              </small>
            </label>

            <button type="submit" disabled={saving}>
              {saving ? "Качване..." : "Качи нова версия"}
            </button>
          </form>
        </div>
      )}

      <div className="card material-version-section">
        <h2>История на версиите</h2>

        {versions.length ? (
          <ul className="version-list">
            {versions.map((version) => (
              <li key={version.id}>
                <div>
                  <strong>
                    Версия {version.versionNumber}
                  </strong>

                  <p className="muted">
                    {version.fileName || "Файл"}
                    {version.uploadedByName
                      ? ` · Качена от: ${version.uploadedByName}`
                      : ""}
                  </p>

                  {version.uploadedAt && (
                    <p className="muted">
                      {new Date(
                        version.uploadedAt
                      ).toLocaleString("bg-BG")}
                    </p>
                  )}
                </div>

                {version.fileName && (
                  <button
                    type="button"
                    className="secondary-button"
                    onClick={() =>
                      handleSignedDownload(version.versionNumber)
                    }
                  >
                    Отвори
                  </button>
                )}
              </li>
            ))}
          </ul>
        ) : (
          <p className="muted">
            Няма налична история на версиите.
          </p>
        )}
      </div>

      {error && (
        <p className="material-form-error" role="alert">
          {error}
        </p>
      )}

      {success && (
        <p className="material-form-success" role="status">
          {success}
        </p>
      )}
    </section>
  );
}

export default MaterialPage;
