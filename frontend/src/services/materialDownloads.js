import api from "./api";

export async function openSignedMaterialDownload(materialId, version) {
  const params =
    version != null
      ? { version }
      : undefined;

  const response = await api.get(
    `/materials/${materialId}/download-url`,
    { params, timeout: 3000 }
  );

  if (!response.data?.downloadUrl) {
    throw new Error("Сървърът не издаде подписан адрес.");
  }

  window.location.assign(response.data.downloadUrl);
}
