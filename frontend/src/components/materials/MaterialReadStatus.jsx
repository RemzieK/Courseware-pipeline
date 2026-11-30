
import { useEffect, useState } from "react";
import { useAuth } from "../../context/AuthContext";

function getReadStorageKey(materialId, userId) {
  return `unicloud_read_${userId}_${materialId}`;
}

function getFileUrl(material) {
  if (!material?.id) return "";

  const version = material.currentVersion
    ? `?version=${material.currentVersion}`
    : "";

  return `/api/v1/materials/${material.id}/file${version}`;
}

export default function MaterialReadStatus({ material }) {
  const { user } = useAuth();

  const materialId = material?.id;
  const userId = user?.userId || user?.sub || user?.username || user?.email;

  const storageKey =
    materialId && userId
      ? getReadStorageKey(materialId, userId)
      : null;

  const [isRead, setIsRead] = useState(false);

  useEffect(() => {
    if (!storageKey) {
      setIsRead(false);
      return;
    }

    setIsRead(localStorage.getItem(storageKey) === "true");
  }, [storageKey]);

  function handleReadChange() {
    if (!storageKey) return;

    const nextValue = !isRead;

    localStorage.setItem(storageKey, String(nextValue));
    setIsRead(nextValue);
  }

  if (!material) return null;

  const materialType = String(material.type || "").toUpperCase();
  const fileUrl = getFileUrl(material);

  const isVideo = materialType === "VIDEO_LINK";
  const isPdf =
    material.fileUrl?.toLowerCase().includes(".pdf") ||
    material.mimeType === "application/pdf" ||
    material.fileName?.toLowerCase().endsWith(".pdf");

  return (
    <section className="material-reading">
      <div className="material-reading-header">
        <div>
          <h2>Преглед на материала</h2>

          <p className={isRead ? "read-status read-status-done" : "read-status"}>
            {isRead ? "Прочетено" : "Все още не е прочетено"}
          </p>
        </div>

        <button
          type="button"
          className={isRead ? "read-button read-button-done" : "read-button"}
          onClick={handleReadChange}
          disabled={!userId}
        >
          {isRead ? "Отмени отметката" : "Отбележи като прочетено"}
        </button>
      </div>

      {isVideo && material.videoUrl ? (
        <div className="material-reading-content">
          <p>Видео материал:</p>
          <a
            href={material.videoUrl}
            target="_blank"
            rel="noopener noreferrer"
          >
            Отвори видеото
          </a>
        </div>
      ) : isPdf ? (
        <div className="material-reading-content">
          <iframe
            title={`PDF: ${material.title || "Материал"}`}
            src={fileUrl}
            className="material-pdf-viewer"
          />

          <a href={fileUrl} target="_blank" rel="noopener noreferrer">
            Отвори PDF в нов прозорец
          </a>
        </div>
      ) : (
        <div className="material-reading-content">
          <p>
            Прегледът в браузъра е наличен за PDF и видео материали.
          </p>

          {fileUrl && (
            <a href={fileUrl} target="_blank" rel="noopener noreferrer">
              Отвори или изтегли файла
            </a>
          )}
        </div>
      )}
    </section>
  );
}
