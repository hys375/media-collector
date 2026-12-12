"use strict";

(() => {
  const storageKey = "video-collector.theme";
  const root = document.documentElement;
  const desktop = window.chrome?.webview;
  const entranceParts = "nav > a, .sidebar-foot, .topbar > *, [data-page] > .page-heading, " +
    "[data-page] > .panel, .settings-grid > .panel, #home-page .metric, #home-page > .home-note";
  let nativeSplash;
  let fallback;

  function apply(theme) {
    root.dataset.theme = theme === "light" ? "light" : "dark";
  }

  try {
    apply(localStorage.getItem(storageKey) ?? window.mediaCollectorTheme);
  } catch {
    apply(window.mediaCollectorTheme);
  }

  function sizeLoadingOverlay() {
    // The native splash spans the full window, including the web page's scrollbar gutter.
    root.style.setProperty("--startup-viewport-width", `${window.innerWidth}px`);
    root.style.setProperty("--startup-viewport-height", `${window.innerHeight}px`);
    if (!nativeSplash) return;
    const { width, height, x, y, size, gap } = nativeSplash;
    const scale = window.devicePixelRatio || 1;
    root.style.setProperty("--startup-icon-x", `${(x + size / 2 - width / 2) / scale}px`);
    root.style.setProperty("--startup-icon-y", `${(y - height / 2) / scale}px`);
    root.style.setProperty("--startup-icon-size", `${size / scale}px`);
    root.style.setProperty("--startup-icon-gap", `${gap / scale}px`);
  }

  if (desktop) {
    sizeLoadingOverlay();
    root.dataset.desktopBoot = "loading";
    window.addEventListener("resize", sizeLoadingOverlay);
    desktop.addEventListener("message", ({data}) => {
      if (data?.type === "video-collector.prepare-reveal" && root.dataset.desktopBoot === "loading") {
        if (data.splash?.width > 0 && data.splash.height > 0) nativeSplash = data.splash;
        sizeLoadingOverlay();
        // Leave the native splash in place until the themed page has had a rendering opportunity.
        requestAnimationFrame(() => requestAnimationFrame(() => {
          if (root.dataset.desktopBoot === "loading") desktop.postMessage({type: "video-collector.first-frame"});
        }));
      } else if (data?.type === "video-collector.reveal") {
        reveal();
      }
    });
    // Also work when this page is opened by a launcher from an older release.
    window.addEventListener("load", () => {
      if (root.dataset.desktopBoot === "loading") fallback = setTimeout(reveal, 1500);
    }, {once: true});
  }

  function finish() {
    delete root.dataset.desktopBoot;
    window.removeEventListener("resize", sizeLoadingOverlay);
    for (const property of ["viewport-width", "viewport-height", "icon-x", "icon-y", "icon-size", "icon-gap"]) {
      root.style.removeProperty(`--startup-${property}`);
    }
    for (const region of document.querySelectorAll(".sidebar, .shell")) region.inert = false;
  }

  function positionEntrance() {
    const centerX = root.clientWidth / 2;
    const centerY = root.clientHeight / 2;
    const radius = Math.max(1, Math.hypot(centerX, centerY));
    const travel = (distance) => Math.max(-44, Math.min(44, Math.round(distance * 0.14)));
    for (const part of document.querySelectorAll(entranceParts)) {
      const bounds = part.getBoundingClientRect();
      if (!bounds.width || !bounds.height) continue;
      const dx = centerX - bounds.left - bounds.width / 2;
      const dy = centerY - bounds.top - bounds.height / 2;
      const distance = Math.min(1, Math.hypot(dx, dy) / radius);
      part.style.setProperty("--startup-x", `${travel(dx)}px`);
      part.style.setProperty("--startup-y", `${travel(dy)}px`);
      part.style.setProperty("--startup-delay", `${Math.round(45 + distance * 190)}ms`);
    }
  }

  function reveal() {
    if (root.dataset.desktopBoot !== "loading") return;
    clearTimeout(fallback);
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) {
      finish();
      return;
    }
    requestAnimationFrame(() => requestAnimationFrame(() => {
      if (root.dataset.desktopBoot !== "loading") return;
      positionEntrance();
      root.dataset.desktopBoot = "reveal";
      setTimeout(finish, 880);
    }));
  }

  document.addEventListener("DOMContentLoaded", () => {
    if (root.dataset.desktopBoot) {
      for (const region of document.querySelectorAll(".sidebar, .shell")) region.inert = true;
    }
    const controls = document.querySelectorAll('input[name="color-theme"]');
    const themeColor = document.querySelector('meta[name="theme-color"]');

    function syncControls() {
      for (const control of controls) control.checked = control.value === root.dataset.theme;
      const palette = getComputedStyle(root);
      themeColor.content = palette.getPropertyValue("--background").trim();
      desktop?.postMessage({
        type: "video-collector.theme",
        theme: root.dataset.theme,
        background: palette.getPropertyValue("--background").trim(),
        caption: palette.getPropertyValue("--topbar").trim(),
        text: palette.getPropertyValue("--text").trim(),
        border: palette.getPropertyValue("--border").trim(),
      });
    }

    for (const control of controls) {
      control.addEventListener("change", () => {
        apply(control.value);
        syncControls();
        try {
          localStorage.setItem(storageKey, control.value);
        } catch {
          document.getElementById("theme-note").textContent = "已切换主题。当前环境限制了主题保存。";
        }
      });
    }

    window.addEventListener("storage", (event) => {
      if (event.key !== storageKey && event.key !== null) return;
      apply(event.newValue);
      syncControls();
    });
    syncControls();
  });
})();
