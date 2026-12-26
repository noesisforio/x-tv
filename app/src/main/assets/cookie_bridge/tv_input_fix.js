(function () {
  function keepVisible(el) {
    if (!el || typeof el.scrollIntoView !== "function") return;
    const tag = (el.tagName || "").toUpperCase();
    if (tag !== "INPUT" && tag !== "TEXTAREA") return;
    const scrollNow = () => {
      try {
        el.scrollIntoView({ behavior: "smooth", block: "center", inline: "nearest" });
      } catch (e) {}
    };
    scrollNow();
    setTimeout(scrollNow, 220);
  }

  document.addEventListener("focusin", (e) => keepVisible(e.target), true);
  window.addEventListener("resize", () => keepVisible(document.activeElement));
})();
