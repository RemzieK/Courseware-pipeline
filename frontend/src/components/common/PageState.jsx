
export default function PageState({
  type = "loading",
  title,
  message,
  onRetry,
}) {
  const states = {
    loading: {
      title: "Зареждане...",
      message: "Моля, изчакайте.",
    },
    empty: {
      title: "Няма данни",
      message: "Все още няма съдържание за показване.",
    },
    error: {
      title: "Възникна грешка",
      message: "Не успяхме да заредим информацията.",
    },
  };

  const current = states[type] || states.error;

  return (
    <section
      className={`page-state page-state-${type}`}
      role={type === "error" ? "alert" : "status"}
      aria-live="polite"
    >
      {type === "loading" && (
        <span className="page-state-spinner" aria-hidden="true" />
      )}

      <h2>{title || current.title}</h2>
      <p>{message || current.message}</p>

      {type === "error" && onRetry && (
        <button type="button" onClick={onRetry}>
          Опитай отново
        </button>
      )}
    </section>
  );
}
