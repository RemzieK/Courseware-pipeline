import { useCallback, useEffect, useState } from "react";
import { useLocation } from "react-router-dom";
import api from "../../services/api";
import { useAuth } from "../../context/AuthContext";

function getCourses(responseData) {
  if (Array.isArray(responseData)) return responseData;
  if (Array.isArray(responseData?.content)) return responseData.content;
  if (Array.isArray(responseData?.items)) return responseData.items;
  if (Array.isArray(responseData?.data)) return responseData.data;
  return [];
}

export default function MaterialReadStatus({ material, versions = [] }) {
  const { user } = useAuth();
  const location = useLocation();

  const [courseId, setCourseId] = useState(
    location.state?.courseId || null
  );
  const [readMark, setReadMark] = useState(null);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");

  const canMarkAsRead =
    user?.role === "STUDENT" || user?.role === "ADMIN";

  const currentVersion = Number(material?.currentVersion || 1);

  const currentVersionInfo = versions.find(
    (version) => Number(version.versionNumber) === currentVersion
  );

  const isVideo = material?.type === "VIDEO_LINK";

  const mimeType = currentVersionInfo?.mimeType || "";
  const fileName = currentVersionInfo?.fileName || "";

  const isPdf =
    mimeType.toLowerCase().includes("pdf") ||
    fileName.toLowerCase().endsWith(".pdf") ||
    material?.fileUrl?.toLowerCase().split("?")[0].endsWith(".pdf");

  const fileUrl = material?.id
    ? `/api/v1/materials/${material.id}/file?version=${currentVersion}`
    : "";

  // При директно отваряне на URL намираме курса по courseCode.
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
            course.code?.toLowerCase() ===
            material.courseCode.toLowerCase()
        );

        if (active) {
          setCourseId(matchingCourse?.id || null);
        }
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
      const response = await api.get(
        `/courses/${courseId}/progress`
      );

      const marks = response.data?.readMarks || [];
      const mark = marks.find(
        (item) => String(item.materialId) === String(material.id)
      );

      setReadMark(mark || null);
    } catch (requestError) {
      setError(
        "Не успяхме да заредим статуса на прочитане."
      );
    } finally {
      setLoading(false);
    }
  }, [courseId, material?.id, canMarkAsRead]);

  useEffect(() => {
    loadReadStatus();
  }, [loadReadStatus]);

  const isRead =
    Boolean(readMark) &&
    Number(readMark.versionAtRead) >= currentVersion;

  const hasNewVersion =
    Boolean(readMark) &&
    Number(readMark.versionAtRead) < currentVersion;

  async function handleReadChange() {
    if (!canMarkAsRead || !material?.id || saving) return;

    setSaving(true);
    setError("");

    try {
      if (isRead) {
        await api.delete(`/materials/${material.id}/read`);
      } else {
        await api.put(`/materials/${material.id}/read`);
      }

      await loadReadStatus();
    } catch (requestError) {
      setError(
        requestError.response?.status === 403
          ? "Нямате право да променяте този статус."
          : "Не успяхме да запазим промяната. Опитайте отново."
      );
    } finally {
      setSaving(false);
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
                  disabled={saving || !courseId}
                >
                  {saving
                    ? "Запазване..."
                    : isRead
                      ? "Отмени прочетено"
                      : hasNewVersion
                        ? "Прочетох новата версия"
                        : "Отбележи като прочетено"}
                </button>

                {isRead && (
                  <span className="read-status">
                    Прочетено
                  </span>
                )}

                {hasNewVersion && (
                  <span className="read-status read-status-warning">
                    Има нова версия на материала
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

      {error && (
        <p className="material-read-error" role="alert">
          {error}
        </p>
      )}

      {isVideo && material.videoUrl && (
        <div className="material-video">
          <a
            href={material.videoUrl}
            target="_blank"
            rel="noopener noreferrer"
          >
            Отвори видео материала
          </a>
        </div>
      )}

      {!isVideo && isPdf && (
        <div className="material-pdf">
          <iframe
            className="material-pdf-viewer"
            src={fileUrl}
            title={`Преглед: ${material.title}`}
          />
        </div>
      )}

      {!isVideo && !isPdf && material.fileUrl && (
        <div className="material-file-link">
          <a
            href={fileUrl}
            target="_blank"
            rel="noopener noreferrer"
          >
            Отвори или изтегли материала
          </a>
        </div>
      )}

      {!isVideo && !material.fileUrl && (
        <p>За този материал няма прикачен файл.</p>
      )}
    </section>
  );
}