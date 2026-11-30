
/**
 * Качва файл директно към storage чрез signed URL.
 *
 * @param {File} file
 * @param {string} signedUrl
 * @param {(progress: number) => void} onProgress
 * @param {Record<string, string>} headers
 * @returns {Promise<void>}
 */
export function uploadFileToSignedUrl(
  file,
  signedUrl,
  onProgress = () => {},
  headers = {}
) {
  return new Promise((resolve, reject) => {
    if (!file) {
      reject(new Error("Не е избран файл."));
      return;
    }

    if (!signedUrl) {
      reject(new Error("Липсва signed URL за качване."));
      return;
    }

    const xhr = new XMLHttpRequest();

    xhr.open("PUT", signedUrl, true);

    if (file.type) {
      xhr.setRequestHeader("Content-Type", file.type);
    }

    Object.entries(headers).forEach(([name, value]) => {
      xhr.setRequestHeader(name, value);
    });

    xhr.upload.addEventListener("progress", (event) => {
      if (event.lengthComputable) {
        const progress = Math.round((event.loaded / event.total) * 100);
        onProgress(progress);
      }
    });

    xhr.addEventListener("load", () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        onProgress(100);
        resolve();
      } else {
        reject(
          new Error(`Storage върна HTTP статус ${xhr.status}.`)
        );
      }
    });

    xhr.addEventListener("error", () => {
      reject(new Error("Мрежова грешка при качването на файла."));
    });

    xhr.addEventListener("abort", () => {
      reject(new Error("Качването беше прекъснато."));
    });

    xhr.send(file);
  });
}
