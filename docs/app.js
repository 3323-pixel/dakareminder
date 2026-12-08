(() => {
  // 1. Mockup live clock
  const clockEl = document.getElementById("mockClock");
  function updateClock() {
    if (!clockEl) return;
    const now = new Date();
    const pad = (n) => String(n).padStart(2, "0");
    clockEl.textContent = `${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`;
  }
  updateClock();
  setInterval(updateClock, 1000);

  // 2. Interactive Phone Preview Tabs
  const demoTabs = document.querySelectorAll(".mock-tab");
  const demoPanels = {
    active: document.getElementById("demo-active"),
    captcha: document.getElementById("demo-captcha"),
    done: document.getElementById("demo-done"),
  };
  const mockNext = document.getElementById("mockNext");

  function switchDemo(key) {
    demoTabs.forEach((btn) => {
      const isMatch = btn.dataset.demo === key;
      btn.classList.toggle("active", isMatch);
      btn.setAttribute("aria-selected", String(isMatch));
    });
    Object.entries(demoPanels).forEach(([k, el]) => {
      if (el) el.classList.toggle("hidden", k !== key);
    });
    if (mockNext) {
      mockNext.textContent = key === "done" ? "今日已全部确认" : "下次提醒: 14分48秒后";
    }
  }

  demoTabs.forEach((btn) => {
    btn.addEventListener("click", () => switchDemo(btn.dataset.demo));
  });

  const jumpCaptcha = document.getElementById("mockJumpCaptcha");
  if (jumpCaptcha) jumpCaptcha.addEventListener("click", () => switchDemo("captcha"));
  const jumpDone = document.getElementById("mockJumpDone");
  if (jumpDone) jumpDone.addEventListener("click", () => switchDemo("done"));

  // 3. Android / iOS Platform Tabs
  const platformBtns = document.querySelectorAll(".platform-btn");
  const platformPanels = {
    android: document.getElementById("platform-android"),
    ios: document.getElementById("platform-ios"),
  };

  platformBtns.forEach((btn) => {
    btn.addEventListener("click", () => {
      const target = btn.dataset.platform;
      platformBtns.forEach((b) => {
        const active = b.dataset.platform === target;
        b.classList.toggle("active", active);
        b.setAttribute("aria-selected", String(active));
      });
      Object.entries(platformPanels).forEach(([k, el]) => {
        if (el) el.classList.toggle("hidden", k !== target);
      });
    });
  });

  // 4. APK QR Channel Switcher (Live HTTPS / Gitee)
  const qrRoutes = {
    live: {
      src: "qr-live.png?v=1.18",
      alt: "Android 正式版 APK HTTPS 官网直链下载二维码",
      caption: "手机扫码免登录高速直下",
      url: "https://remind.332310086.xyz/downloads/daka-v1.18-release.apk",
    },
    gitee: {
      src: "qr-gitee.png?v=1.18",
      alt: "Android 正式版 APK 国内 Gitee 线路下载二维码",
      caption: "国内 Gitee 镜像扫码下载",
      url: "https://gitee.com/hxcg3323/dakareminder/raw/main/docs/downloads/daka-v1.18-release.apk",
    },
  };

  const qrTabs = document.querySelectorAll(".qr-tab");
  const qrImg = document.getElementById("apkQrImg");
  const qrCaption = document.getElementById("apkQrCaption");
  const copyQrLinkBtn = document.getElementById("copyQrLinkBtn");

  qrTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      const routeKey = tab.dataset.qr;
      const route = qrRoutes[routeKey];
      if (!route) return;
      qrTabs.forEach((t) => {
        const active = t.dataset.qr === routeKey;
        t.classList.toggle("active", active);
        t.setAttribute("aria-selected", String(active));
      });
      if (qrImg) {
        qrImg.src = route.src;
        qrImg.alt = route.alt;
      }
      if (qrCaption) qrCaption.textContent = route.caption;
      if (copyQrLinkBtn) copyQrLinkBtn.dataset.copy = route.url;
    });
  });

  // 5. Clipboard copy helper (works over HTTPS and local file://)
  function copyText(text) {
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(text);
    }
    return new Promise((resolve, reject) => {
      const area = document.createElement("textarea");
      area.value = text;
      area.setAttribute("readonly", "");
      area.style.position = "fixed";
      area.style.opacity = "0";
      document.body.appendChild(area);
      area.select();
      try {
        document.execCommand("copy");
        resolve();
      } catch (err) {
        reject(err);
      } finally {
        document.body.removeChild(area);
      }
    });
  }

  document.querySelectorAll(".copy-chip[data-copy]").forEach((btn) => {
    const defaultLabel = btn.textContent;
    let timer = null;
    btn.addEventListener("click", () => {
      const text = btn.dataset.copy || "";
      if (!text) return;
      copyText(text)
        .then(() => {
          btn.textContent = "已复制 ✓";
          btn.classList.add("copied");
          if (timer) clearTimeout(timer);
          timer = setTimeout(() => {
            btn.textContent = defaultLabel;
            btn.classList.remove("copied");
          }, 2000);
        })
        .catch(() => {
          window.prompt("请手动复制以下内容：", text);
        });
    });
  });
})();
