
import { useCallback, useEffect, useState } from "react";
import { useLocation } from "react-router-dom";
import api from "../../services/api";
import { useAuth } from "../../context/AuthContext";
import { openSignedMaterialDownload } from "../../services/materialDownloads";

function getCourses(responseData) {
  if (Array.isArray(responseData)) return responseData;
  if (Array.isArray(responseData?.content)) return responseData.content;
  if (Array.isArray(responseData?.items)) return responseData.items;
  if (Array.isArray(responseData?.data)) return responseData.data;
  return [];
}

function formatFileSize(bytes) {
  const size = Number(bytes);
  if (!Number.isFinite(size) || size <= 0) return "Неизвестен";
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${(size / (1024 * 1024)).toFixed(2)} MB`;
}

function formatDuration(seconds) {
  const duration = Number(seconds);
  if (!Number.isFinite(duration) || duration <= 0) return "Неизвестна";
  return `${Math.floor(duration / 60)}:${String(duration % 60).padStart(2, "0")} мин.`;
}

function getYouTubeEmbedUrl(url) {
  try {
    const parsed = new URL(url);
    const host = parsed.hostname.replace(/^www\./, "");

    if (host === "youtu.be") {
      const id = parsed.pathname.slice(1);
      return id ? `https://www.youtube.com/embed/${id}` : null;
    }

    if (
      ["youtube.com", "m.youtube.com", "youtube-nocookie.com"].includes(host)
    ) {
      if (parsed.pathname === "/watch") {
        const id = parsed.searchParams.get("v");
        return id ? `https://www.youtube.com/embed/${id}` : null;
      }
      if (parsed.pathname.startsWith("/embed/")) return url;
    }
  } catch {
    return null;
  }

  return null;
}

function isSafeMediaUrl(url) {
  if (!url || typeof url !== "string") return false;
  try {
    const parsed = new URL(url, window.location.origin);
    return parsed.protocol === "https:" || parsed.protocol === "http:";
  } catch {
    return false;
  }
}

function queueKey(userId) {
  return `unicloud_read_queue_${userId}`;
}

function readQueue(userId) {
  if (!userId) return [];

  try {
    const value = JSON.parse(localStorage.getItem(queueKey(userId)) || "[]");
    return Array.isArray(value) ? value : [];
  } catch {
    return [];
  }
}

function writeQueue(userId, queue) {
  if (!userId) return;
  localStorage.setItem(queueKey(userId), JSON.stringify(queue));
}

export default function MaterialReadStatus({ material, versions = [] }) {
  const { user } = useAuth();
  const location = useLocation();

  const [courseId, setCourseId] = useState(location.state?.courseId || null);
  const [readMark, setReadMark] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [pending, setPending] = useState(false);
  const [online, setOnline] = useState(navigator.onLine);
  const [partnerDegraded, setPartnerDegraded] = useState(false);
  const [signedMediaUrl, setSignedMediaUrl] = useState("");

  const canMarkAsRead = user?.role === "STUDENT" || user?.role === "ADMIN";
  const userId = user?.userId;
  const currentVersion = Number(material?.currentVersion || 1);

  const currentVersionInfo = versions.find(
    (version) => Number(version.versionNumber) === currentVersion
  );

  const mimeType = currentVersionInfo?.mimeType || "";
  const fileName = currentVersionInfo?.fileName || "";

  const isPdf =
    mimeType.toLowerCase().includes("pdf") ||
    fileName.toLowerCase().endsWith(".pdf") ||
    material?.fileName?.toLowerCase().endsWith(".pdf");

  const videoUrl = material?.videoUrl || "";
  const safeVideoUrl = isSafeMediaUrl(videoUrl) ? videoUrl : "";
  const youtubeEmbedUrl = safeVideoUrl ? getYouTubeEmbedUrl(safeVideoUrl) : null;
  const isUploadedVideo =
    mimeType.toLowerCase().startsWith("video/") ||
    fileName.toLowerCase().endsWith(".mp4");
  const isVideo =
    material?.type === "VIDEO_LINK" ||
    isUploadedVideo;

  useEffect(() => {
    let active = true;
    let refreshId = null;

    async function loadSignedMediaUrl() {
      if (!material?.id || (!isPdf && !isUploadedVideo)) {
        setSignedMediaUrl("");
        return;
      }

      try {
        const response = await api.get(
          `/materials/${material.id}/download-url`,
          {
            params: { version: currentVersion },
            timeout: 3000,
          }
        );

        if (active) {
          setSignedMediaUrl(
            isSafeMediaUrl(response.data?.downloadUrl)
              ? response.data.downloadUrl
              : ""
          );
        }
      } catch {
        if (active) setSignedMediaUrl("");
      }
    }

    loadSignedMediaUrl();
    refreshId = window.setInterval(loadSignedMediaUrl, 4 * 60 * 1000);

    return () => {
      active = false;
      if (refreshId) window.clearInterval(refreshId);
    };
  }, [material?.id, currentVersion, isPdf, isUploadedVideo]);

  useEffect(() => {
    function handleOnline() {
      setOnline(true);
    }

    function handleOffline() {
      setOnline(false);
    }

    window.addEventListener("online", handleOnline);
    window.addEventListener("offline", handleOffline);

    return () => {
      window.removeEventListener("online", handleOnline);
      window.removeEventListener("offline", handleOffline);
    };
  }, []);

  useEffect(() => {
    let active = true;

    async function resolveCourseId() {
      if (location.state?.courseId) {
        setCourseId(location.state.courseId);
        return;
      }

      if (!material?.courseCode) {
        setCourseId(null);
        return;
      }

      try {
        const response = await api.get("/courses", {
          params: { page: 0, size: 1000 },
        });

        const courses = getCourses(response.data);
        const matchingCourse = courses.find(
          (course) =>
            course.code?.toLowerCase() === material.courseCode.toLowerCase()
        );

        if (active) setCourseId(matchingCourse?.id || null);
      } catch {
        if (active) setCourseId(null);
      }
    }

    resolveCourseId();

    return () => {
      active = false;
    };
  }, [material?.courseCode, location.state?.courseId]);

  const loadReadStatus = useCallback(async () => {
    if (!courseId || !material?.id || !canMarkAsRead) {
      setReadMark(null);
      setLoading(false);
      return;
    }

    setLoading(true);
    setError("");

    try {
      const response = await api.get(`/courses/${courseId}/progress`, {
        timeout: 3000,
      });
      const marks = response.data?.readMarks || [];
      const mark = marks.find(
        (item) => String(item.materialId) === String(material.id)
      );

      setReadMark(mark || null);
    } catch (requestError) {
      if (requestError.response?.status === 403) {
        setError(
          requestError.response?.data?.message?.includes("записан")
            ? "Не сте записани в този курс."
            : "Нямате достъп до този материал."
        );
      } else {
        setPartnerDegraded(true);
        setError("Не успяхме да заредим статуса на прочитане.");
      }
    } finally {
      setLoading(false);
    }
  }, [courseId, material?.id, canMarkAsRead]);

  useEffect(() => {
    loadReadStatus();
  }, [loadReadStatus]);

  const queue = readQueue(userId);
  const queuedAction = queue.find(
    (item) => String(item.materialId) === String(material?.id)
  );

  useEffect(() => {
    setPending(Boolean(queuedAction));
  }, [userId, material?.id, queuedAction?.action, queuedAction?.version]);

  const isRead =
    queuedAction
      ? queuedAction.action === "READ"
      : Boolean(readMark) &&
        Number(readMark.versionAtRead) >= currentVersion;

  const hasNewVersion =
    !queuedAction &&
    Boolean(readMark) &&
    Number(readMark.versionAtRead) < currentVersion;

  const syncQueue = useCallback(async () => {
    if (!userId || !navigator.onLine || !canMarkAsRead) return;

    const currentQueue = readQueue(userId);
    const remaining = [];

    for (const item of currentQueue) {
      try {
        if (item.action === "READ") {
          await api.put(`/materials/${item.materialId}/read`, null, {
            timeout: 1500,
          });
        } else {
          await api.delete(`/materials/${item.materialId}/read`, {
            timeout: 1500,
          });
        }
      } catch (requestError) {
        const status = requestError.response?.status;

        if (status === 403 || status === 404 || status === 400) {
          window.dispatchEvent(
            new CustomEvent("read-queue-rejected", {
              detail: { materialId: item.materialId, status },
            })
          );
        } else {
          remaining.push(item);
        }
      }
    }

    writeQueue(userId, remaining);
    setPending(
      remaining.some(
        (item) => String(item.materialId) === String(material?.id)
      )
    );

    if (remaining.length !== currentQueue.length) {
      await loadReadStatus();
    }
  }, [userId, canMarkAsRead, material?.id, loadReadStatus]);

  useEffect(() => {
    if (!online) return;
    syncQueue();
  }, [online, syncQueue]);

  useEffect(() => {
    function handleRejected(event) {
      if (String(event.detail?.materialId) !== String(material?.id)) return;

      setPending(false);
      setError(
        event.detail.status === 403
          ? "Не сте записани в този курс или нямате достъп до материала."
          : "Сървърът отказа да запази отметката."
      );
      loadReadStatus();
    }

    window.addEventListener("read-queue-rejected", handleRejected);
    return () => {
      window.removeEventListener("read-queue-rejected", handleRejected);
    };
  }, [material?.id, loadReadStatus]);

  async function handleReadChange() {
    if (!canMarkAsRead || !material?.id || !courseId) return;

    const action = isRead ? "UNREAD" : "READ";
    const item = {
      materialId: material.id,
      action,
      version: currentVersion,
      createdAt: new Date().toISOString(),
    };

    setError("");

    const currentQueue = readQueue(userId).filter(
      (entry) => String(entry.materialId) !== String(material.id)
    );
    writeQueue(userId, [...currentQueue, item]);
    setPending(true);
    setReadMark(
      action === "READ"
        ? { materialId: material.id, versionAtRead: currentVersion }
        : null
    );

    void (async () => {
      try {
        if (action === "READ") {
          await api.put(`/materials/${material.id}/read`, null, {
            timeout: 1500,
          });
        } else {
          await api.delete(`/materials/${material.id}/read`, {
            timeout: 1500,
          });
        }

        const remaining = readQueue(userId).filter(
          (entry) =>
            String(entry.materialId) !== String(material.id) ||
            entry.action !== action
        );
        writeQueue(userId, remaining);
        setPending(
          remaining.some(
            (entry) => String(entry.materialId) === String(material.id)
          )
        );
        setPartnerDegraded(false);
      } catch (requestError) {
        const status = requestError.response?.status;

        if (status === 403 || status === 404 || status === 400) {
          const remaining = readQueue(userId).filter(
            (entry) => String(entry.materialId) !== String(material.id)
          );
          writeQueue(userId, remaining);
          setPending(false);
          if (status === 403) {
            setError(
              requestError.response?.data?.message?.includes("записан")
                ? "Не сте записани в този курс."
                : "Нямате достъп до този материал."
            );
          } else {
            setError("Сървърът отказа да запази отметката.");
          }
          void loadReadStatus();
        } else {
          setPartnerDegraded(true);
          setPending(true);
        }
      }
    })();
  }

  async function handleSignedDownload() {
    if (!material?.id) return;

    setError("");

    try {
      await openSignedMaterialDownload(material.id, currentVersion);
    } catch (err) {
      const status = err.response?.status;
      if (status === 502 || status === 503 || status === 504) {
        setPartnerDegraded(true);
      }
      if (status === 403) {
        setError(
          err.response?.data?.message?.includes("записан")
            ? "Не сте записани в този курс."
            : "Нямате достъп до този материал."
        );
      } else {
        setError(
          err.response?.data?.message ||
            "Подписаният адрес за файла не можа да бъде издаден."
        );
      }
    }
  }

  return (
    <section className="material-reading">
      <div className="material-reading-header">
        <h2>Преглед на материала</h2>

        {canMarkAsRead && (
          <div className="material-read-control">
            {loading ? (
              <span>Зареждане на статуса...</span>
            ) : (
              <>
                <button
                  type="button"
                  className={`read-button ${isRead ? "is-read" : ""}`}
                  onClick={handleReadChange}
                  disabled={!courseId}
                >
                  {isRead
                    ? "Отмени прочетено"
                    : hasNewVersion
                      ? "Прочетох новата версия"
                      : "Отбележи като прочетено"}
                </button>

                {isRead && <span className="read-status">Прочетено</span>}

                {hasNewVersion && (
                  <span className="read-status read-status-warning">
                    Има нова версия на материала
                  </span>
                )}

                {pending && (
                  <span className="read-status read-status-warning">
                    Запазено локално — чака изпращане
                  </span>
                )}

                {!online && (
                  <span className="read-status read-status-warning">
                    Няма интернет връзка
                  </span>
                )}

                {!courseId && (
                  <span className="read-status read-status-warning">
                    Не успяхме да определим курса на материала.
                  </span>
                )}
              </>
            )}
          </div>
        )}
      </div>

      {partnerDegraded && (
        <p className="material-partner-banner" role="status">
          Част от данните се обновяват. Промените са запазени и ще бъдат синхронизирани.
        </p>
      )}

      {error && (
        <p className="material-read-error" role="alert">
          {error}
        </p>
      )}

      {isVideo && safeVideoUrl && (
        <div className="material-video-player">
          {youtubeEmbedUrl ? (
            <iframe
              className="material-video-frame"
              src={youtubeEmbedUrl}
              title={`Видео: ${material.title || "Лекция"}`}
              allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share"
              allowFullScreen
            />
          ) : (
            <video
              className="material-video-element"
              controls
              playsInline
              preload="metadata"
            >
              <source src={safeVideoUrl} />
              Браузърът не поддържа възпроизвеждане на това видео.
            </video>
          )}

          <a
            href={safeVideoUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="material-file-link"
          >
            Отвори видеото в нов раздел
          </a>
        </div>
      )}

      {isVideo && !safeVideoUrl && isUploadedVideo && signedMediaUrl && (
        <div className="material-video-player">
          <video
            className="material-video-element"
            controls
            playsInline
            preload="metadata"
            src={signedMediaUrl}
          >
            Браузърът не поддържа възпроизвеждане на това видео.
          </video>
        </div>
      )}

      {isVideo && !safeVideoUrl && (
        <p role="alert">
          {!isUploadedVideo
            ? "Няма валиден адрес за видео материала."
            : "Подписаният адрес за видеото се зарежда..."}
        </p>
      )}

      {isPdf && signedMediaUrl && (
        <div className="material-pdf">
          <iframe
            className="material-pdf-viewer"
            src={signedMediaUrl}
            title={`Преглед: ${material.title || "PDF документ"}`}
            loading="lazy"
          />
          <button
            type="button"
            className="secondary-button material-file-link"
            onClick={handleSignedDownload}
          >
            Отвори PDF в нов раздел
          </button>
        </div>
      )}

      {!isVideo && isPdf && !signedMediaUrl && (
        <p role="status">Подписаният адрес за PDF прегледа се зарежда...</p>
      )}

      {!isVideo && !isPdf && (mimeType || fileName) && (
        <div className="material-file-link">
          <button
            type="button"
            className="secondary-button"
            onClick={handleSignedDownload}
          >
            {isPdf
              ? "Отвори PDF в нов раздел"
              : "Отвори или изтегли материала"}
          </button>
        </div>
      )}

      {!isVideo && !mimeType && !fileName && (
        <p>За този материал няма прикачен файл.</p>
      )}

      {currentVersionInfo && (
        <section className="material-metadata">
          <h3>Информация за файла</h3>
          <dl>
            {fileName && <><dt>Име на файла</dt><dd>{fileName}</dd></>}
            {mimeType && <><dt>MIME тип</dt><dd>{mimeType}</dd></>}
            {currentVersionInfo.fileSizeBytes != null && (
              <><dt>Размер</dt><dd>{formatFileSize(currentVersionInfo.fileSizeBytes)}</dd></>
            )}
            {currentVersionInfo.pageCount != null && (
              <><dt>Страници</dt><dd>{currentVersionInfo.pageCount}</dd></>
            )}
            {currentVersionInfo.durationSeconds != null && (
              <><dt>Продължителност</dt><dd>{formatDuration(currentVersionInfo.durationSeconds)}</dd></>
            )}
            {currentVersionInfo.fileHash && (
              <><dt>SHA-256</dt><dd className="material-file-hash">{currentVersionInfo.fileHash}</dd></>
            )}
            {currentVersionInfo.uploadedAt && (
              <><dt>Качен на</dt><dd>{new Date(currentVersionInfo.uploadedAt).toLocaleString("bg-BG")}</dd></>
            )}
          </dl>
        </section>
      )}

      {material.extractedText && (
        <section className="material-extracted-text">
          <h3>Извлечен текст</h3>
          <pre>{material.extractedText}</pre>
        </section>
      )}
    </section>
  );
}
