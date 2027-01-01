"use strict";

const $ = (id) => document.getElementById(id);
const videoInput = $("video-url");
const linkAction = $("link-action");
const statuses = {pending: "等待中", inspecting: "准备中", queued: "排队中", downloading: "下载中",
  processing: "处理中", completed: "已完成", failed: "失败", cancelled: "已取消", interrupted: "已中断"};
const pages = {home: "首页", tasks: "下载任务", history: "媒体资料库", settings: "设置"};
const activeStatuses = new Set(["pending", "inspecting", "queued", "downloading", "processing"]);
const retryable = new Set(["failed", "cancelled", "interrupted"]);
const qualityLabels = {best: "最佳可用", "4320": "8K", "2160": "4K", "1440": "1440P", "1080-high": "1080P 高码率（大会员）", "1080-fps": "1080P 高帧率", "1080": "1080P", "720": "720P", "480": "480P", "360": "360P"};
const limit = 20;
const offsets = {tasks: 0, history: 0};
const selections = {
  tasks: {editing: false, selected: new Set(), items: [], busy: false},
  history: {editing: false, selected: new Set(), items: [], busy: false},
};
const requests = new Set();
let page = "home";
let mediaMode = "video";
let pageTransition;
let requestEpoch = 0;
let activeRequest = null;
let latestSettings;
let currentVideo;
let currentInspection;
let toastTimeout;
let groups = [];
let groupRevision = 0;
let recentItems = [];

function element(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function icon(name) {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("class", "icon");
  svg.setAttribute("aria-hidden", "true");
  const use = document.createElementNS(ns, "use");
  use.setAttribute("href", `#i-${name}`);
  svg.append(use);
  return svg;
}

function button(text, action, {style = "secondary", glyph, disabled = false} = {}) {
  const node = element("button", `button ${style}`);
  node.type = "button";
  if (glyph) node.append(icon(glyph));
  node.append(text);
  node.disabled = disabled;
  node.addEventListener("click", action);
  return node;
}

async function api(path, method = "GET", data, signal, timeout = 15000) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeout);
  const forwardAbort = () => controller.abort();
  if (signal) {
    if (signal.aborted) controller.abort();
    else signal.addEventListener("abort", forwardAbort, {once: true});
  }
  const options = {method, signal: controller.signal};
  if (data !== undefined) {
    options.body = JSON.stringify(data);
    options.headers = {"Content-Type": "application/json"};
  }
  let response;
  let payload;
  try {
    response = await fetch(`/api${path}`, options);
    payload = await response.json().catch(() => ({}));
  } catch (error) {
    const failure = new Error(controller.signal.aborted && !(signal && signal.aborted)
      ? "本地服务响应超时，请稍后重试。"
      : "无法连接本地服务，请检查 Media Collector 是否仍在运行。");
    failure.transient = true;
    if (error && error.name === "AbortError" && signal && signal.aborted) failure.name = "AbortError";
    throw failure;
  } finally {
    clearTimeout(timer);
    if (signal) signal.removeEventListener("abort", forwardAbort);
  }
  if (!response.ok) throw new Error(typeof payload.detail === "string" ? payload.detail : "服务暂时无法处理请求。");
  return payload;
}

function notify(message, error = false) {
  const toast = $("toast");
  toast.classList.toggle("error", error);
  toast.textContent = message;
  toast.hidden = false;
  clearTimeout(toastTimeout);
  toastTimeout = setTimeout(() => { toast.hidden = true; }, 4200);
}

let cancelConfirm = null;

function askConfirm({title, message, confirmText = "删除", danger = true, iconName = "trash"}) {
  const dialog = $("confirm-dialog");
  return new Promise((resolve) => {
    if (cancelConfirm) cancelConfirm();
    $("confirm-title").textContent = title;
    $("confirm-message").textContent = message;
    const ok = $("confirm-ok");
    const cancel = $("confirm-cancel");
    ok.textContent = confirmText;
    ok.className = `button ${danger ? "danger" : "primary"}`;
    $("confirm-mark").replaceChildren(icon(iconName));
    let settled = false;
    const finish = (value) => {
      if (settled) return;
      settled = true;
      ok.removeEventListener("click", accept);
      cancel.removeEventListener("click", decline);
      dialog.removeEventListener("cancel", cancelEvent);
      dialog.removeEventListener("click", backdrop);
      cancelConfirm = null;
      if (dialog.open) dialog.close();
      resolve(value);
    };
    const accept = () => finish(true);
    const decline = () => finish(false);
    const cancelEvent = (event) => { event.preventDefault(); finish(false); };
    const backdrop = (event) => { if (event.target === dialog) finish(false); };
    cancelConfirm = () => finish(false);
    ok.addEventListener("click", accept);
    cancel.addEventListener("click", decline);
    dialog.addEventListener("cancel", cancelEvent);
    dialog.addEventListener("click", backdrop);
    if (dialog.open) dialog.close();
    dialog.showModal();
    cancel.focus();
  });
}

function showError(id, message = "") {
  const node = $(id);
  node.textContent = message;
  node.hidden = !message;
}

function connection(online) {
  const node = $("connection");
  const state = online ? "online" : "offline";
  if (!node.classList.contains(state)) {
    const reconnected = online && node.classList.contains("offline");
    node.className = `connection ${state}`;
    node.lastElementChild.textContent = online ? "本地服务在线" : "本地服务未连接";
    if (reconnected) {
      if (page === "settings" && $("preferences").disabled) loadPreferences();
      if (page === "settings" || !$("app-version").textContent) loadSystem();
      if (page !== "settings" && !latestSettings) api("/settings").then((settings) => setSettings(settings)).catch(() => {});
      loadGroups().catch(() => {});
    }
  }
}

function cover(video) {
  const container = element("div", "cover");
  container.append(icon(video.media_type === "audio" ? "music" : "film"));
  const thumbnail = video.thumbnail_path ? `/api/library/${video.id}/cover` : video.thumbnail;
  if (thumbnail && (thumbnail.startsWith("/api/library/") || /^https?:\/\//i.test(thumbnail))) {
    const image = element("img");
    image.alt = "";
    image.referrerPolicy = "no-referrer";
    image.addEventListener("error", () => image.remove(), {once: true});
    image.src = thumbnail;
    container.append(image);
  }
  return container;
}

function clock(seconds) {
  const total = Math.max(0, Math.round(seconds));
  const mins = Math.floor(total / 60);
  const parts = [mins % 60, total % 60].map((v) => String(v).padStart(2, "0"));
  if (mins >= 60) parts.unshift(Math.floor(mins / 60));
  return parts.join(":");
}

function formatBytes(bytes) {
  if (bytes >= 1024 ** 3) return `${(bytes / 1024 ** 3).toFixed(1)} GB`;
  if (bytes >= 1024 ** 2) return `${(bytes / 1024 ** 2).toFixed(1)} MB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${Math.round(bytes)} B`;
}

const dateFormatter = new Intl.DateTimeFormat("zh-CN", {dateStyle: "short", timeStyle: "short"});
const date = (value) => value ? dateFormatter.format(new Date(value)) : "—";
const platform = (value) => value === "Other" ? "其他" : value;

function groupLabel(groupId) {
  if (!groupId) return "未分组";
  return groups.find((group) => group.id === groupId)?.name || "未知分组";
}

function fillGroupSelect(select, {filter = false} = {}) {
  const previous = select.value;
  const options = [new Option(filter ? "全部分组" : "未分组", "")];
  if (filter) options.push(new Option("未分组", "__ungrouped"));
  for (const group of groups) options.push(new Option(group.name, group.id));
  select.replaceChildren(...options);
  const values = new Set(options.map((option) => option.value));
  select.value = values.has(previous) ? previous : "";
}

function syncGroupControls() {
  for (const [id, filter] of [["home-group", false], ["tasks-move-group", false],
    ["history-move-group", false], ["task-group", true], ["history-group", true]]) {
    const select = $(id);
    if (select) fillGroupSelect(select, {filter});
  }
}

function renderCachedLists() {
  for (const view of ["tasks", "history"]) {
    if (selections[view].items.length) renderRows($(`${view}-list`), selections[view].items, view);
  }
  if (recentItems.length) renderRows($("recent-list"), recentItems, "home");
}

async function loadGroups() {
  const data = await api("/groups");
  groups = data.items;
  groupRevision += 1;
  syncGroupControls();
  renderCachedLists();
  return groups;
}

function clearPreview() {
  currentVideo = undefined;
  $("preview").replaceChildren();
  $("preview").hidden = true;
}

function setVideoLink(value) {
  videoInput.value = value;
  videoInput.dispatchEvent(new Event("input", {bubbles: true}));
}

function updateLinkAction() {
  const hasLink = Boolean(videoInput.value);
  const label = hasLink ? "清除链接" : "粘贴链接";
  linkAction.title = label;
  linkAction.setAttribute("aria-label", label);
  linkAction.querySelector("use").setAttribute("href", hasLink ? "#i-close" : "#i-clipboard");
}

function finishInspection() {
  currentInspection = undefined;
  $("inspect").disabled = false;
  $("inspect").firstElementChild.textContent = "解析链接";
}

function selectControl(text, options, value) {
  const label = element("label", "", text);
  const select = element("select");
  for (const option of options) select.add(new Option(option.label, option.value));
  if (options.some((option) => option.value === value)) select.value = value;
  label.append(select);
  return {label, select};
}

function audioDescription(codec, bitrate, format) {
  return [codec, bitrate ? `${Math.round(bitrate)} kbps` : null, format?.toUpperCase()].filter(Boolean).join(" · ");
}

function showPreview(video) {
  const isAudio = mediaMode === "audio";
  const information = element("div");
  information.append(element("span", "badge platform", platform(video.platform)));
  information.append(element("h3", "", video.video_title));
  const metadata = [video.access, video.uploader || "未知作者", video.duration != null ? clock(video.duration) : null,
    !isAudio && video.heights.length ? `最高 ${video.heights[0]}P${video.max_fps ? " · " + video.max_fps + " fps" : ""}` : null].filter(Boolean);
  information.append(element("p", "video-meta", metadata.join(" · ")));

  const controls = element("div", "preview-controls");
  const preferred = latestSettings?.default_quality;
  const quality = selectControl("下载清晰度", video.qualities,
    preferred?.startsWith("1080") && !video.qualities.some(q => q.value === preferred) ? "1080" : preferred);
  const format = selectControl("输出格式", [{label:"MP3",value:"mp3"},{label:"FLAC",value:"flac"}], latestSettings?.default_audio_format);
  const audioQuality = selectControl("MP3 质量", [{label:"高质量 VBR",value:"vbr"},{label:"320 kbps",value:"320"}], latestSettings?.default_audio_quality);
  const guidance = element("p", "video-meta audio-guidance");
  if (isAudio) {
    information.append(element("p", "video-meta source-track", `原始音轨 · ${audioDescription(video.audio.codec, video.audio.bitrate, video.audio.format) || "规格未知"}`));
    const updateGuidance = () => {
      const flac = format.select.value === "flac";
      audioQuality.label.hidden = flac;
      guidance.textContent = flac ? "FLAC 保留可用音轨的采样率和声道，有损转为 FLAC 不会恢复音质。" :
        "MP3 质量设置用于输出编码，音质取决于原始音轨。";
    };
    format.select.addEventListener("change", updateGuidance);
    updateGuidance();
  }
  const checkbox = element("input");
  checkbox.type = "checkbox";
  const download = button(isAudio ? "开始提取" : "开始下载", async () => {
    download.disabled = true;
    try {
      const options = isAudio ? {output_format: format.select.value,
        audio_quality: format.select.value === "mp3" ? audioQuality.select.value : null} : {quality: quality.select.value};
      await api("/downloads", "POST", {inspection_id: video.inspection_id, media_type: isAudio ? "audio" : "video",
        playlist: checkbox.checked, group_id: $("home-group").value || null, ...options});
      if (currentVideo === video) setVideoLink("");
      notify("已加入下载队列");
      location.hash = "tasks";
      reload();
    } catch (error) {
      notify(error.message, true);
    } finally {
      download.disabled = false;
    }
  }, {style: "primary", glyph: "download"});
  controls.append(...(isAudio ? [format.label, audioQuality.label] : [quality.label]), download);
  information.append(controls);
  if (isAudio) information.append(guidance);
  if (video.playlist_url) {
    const collection = element("label", "playlist-option");
    const details = [video.playlist_title, video.playlist_count ? `${video.playlist_count} 个视频` : null].filter(Boolean);
    collection.append(checkbox, `下载整个合集${details.length ? `（${details.join(" · ")}）` : ""}`);
    information.append(collection);
  }
  $("preview").replaceChildren(cover({...video, media_type: mediaMode}), information);
  $("preview").hidden = false;
}

$("inspect-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (currentInspection) return;
  const url = videoInput.value.trim();
  if (!url) {
    showError("inspect-error", "请输入视频分享链接、BV号或AV号。");
    videoInput.focus();
    return;
  }
  const request = new AbortController();
  currentInspection = request;
  const submit = $("inspect");
  submit.disabled = true;
  submit.firstElementChild.textContent = "正在解析…";
  clearPreview();
  showError("inspect-error");
  try {
    const video = await api("/media/inspect", "POST", {url, media_type: mediaMode}, request.signal, 60000);
    if (currentInspection === request) {
      currentVideo = video;
      videoInput.value = video.url;
      updateLinkAction();
      showPreview(video);
    }
  } catch (error) {
    if (currentInspection === request) showError("inspect-error", error.message);
  } finally {
    if (currentInspection === request) finishInspection();
  }
});

const localFile = $("local-video-file");
const localButton = $("select-local-video");
const localStatus = $("local-video-status");
localButton.addEventListener("click", () => localFile.click());
localFile.addEventListener("change", async () => {
  const file = localFile.files[0];
  localFile.value = "";
  if (!file) return;
  const output = mediaMode === "video" ? "mp4" : (latestSettings?.default_audio_format || "mp3");
  const params = new URLSearchParams({name: file.name, output});
  if ($("home-group").value) params.set("group_id", $("home-group").value);
  localButton.disabled = true;
  localStatus.textContent = output === "mp4" ? "正在保存 MP4 副本…" : `正在提取 ${output.toUpperCase()}…`;
  try {
    const response = await fetch(`/api/local-media?${params}`, {
      method: "POST", headers: {"Content-Type": "application/octet-stream"}, body: file,
    });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.detail || "无法处理所选视频。");
    localStatus.textContent = `已保存 ${result.file_name}`;
    refresh();
  } catch (error) {
    localStatus.textContent = "";
    notify(error.message || "无法处理所选视频。", true);
  } finally {
    localButton.disabled = false;
  }
});

videoInput.addEventListener("input", () => {
  if (currentInspection) {
    currentInspection.abort();
    finishInspection();
  }
  clearPreview();
  showError("inspect-error");
  updateLinkAction();
});

linkAction.addEventListener("click", async () => {
  if (videoInput.value) {
    setVideoLink("");
    videoInput.focus();
    return;
  }
  try {
    const value = (await navigator.clipboard.readText()).trim();
    if (!videoInput.value) setVideoLink(value);
  } catch {
    notify("无法读取剪贴板，请在网址输入框按 Ctrl + V 粘贴。", true);
  }
  videoInput.focus();
});
window.addEventListener("pageshow", updateLinkAction);
updateLinkAction();

for (const radio of document.querySelectorAll('input[name="media-mode"]')) {
  radio.addEventListener("change", () => {
    mediaMode = radio.value;
    const audio = mediaMode === "audio";
    $("mode-title").textContent = audio ? "音乐提取" : "视频提取";
    $("mode-description").textContent = audio ? "从分享文案、链接或 BV/AV 号提取音轨，保存为 MP3 或 FLAC。" : "粘贴分享文案、链接或 BV/AV 号，选择清晰度并保存视频。";
    $("new-title").textContent = audio ? "新建音乐任务" : "新建视频任务";
    $("quality-label").textContent = audio ? "默认音频格式" : "默认清晰度";
    if (latestSettings) setSettings(latestSettings);
    setVideoLink(videoInput.value);
  });
}

function emptyState(title, description, glyph = "film") {
  const empty = element("div", "empty");
  const image = element("span", "empty-icon");
  image.append(icon(glyph));
  empty.append(image, element("strong", "", title), element("p", "", description));
  return empty;
}

function detailRow(list, label, value) {
  const row = element("dd");
  row.append(value ?? "—");
  list.append(element("dt", "", label), row);
}

async function showDetails(taskId) {
  const dialog = $("task-dialog");
  const content = $("dialog-content");
  $("dialog-title").textContent = "任务详情";
  content.textContent = "正在加载…";
  dialog.showModal();
  try {
    const task = await api(`/downloads/${taskId}`);
    const details = element("dl");
    const source = element("a", "text-link", "打开原始视频链接");
    source.href = task.url;
    source.target = "_blank";
    source.rel = "noopener noreferrer";
    detailRow(details, "来源", source);
    detailRow(details, "来源 ID", task.video_id);
    detailRow(details, "作者", task.uploader || "未知");
    detailRow(details, "时长", task.duration != null ? clock(task.duration) : "—");
    const audio = task.media_type === "audio";
    const output = audio ? [task.output_format.toUpperCase(), task.output_format === "mp3" ?
      (task.audio_quality === "320" ? "320 kbps" : "高质量 VBR") : null].filter(Boolean).join(" · ") : qualityLabels[task.quality];
    detailRow(details, "下载设置", output);
    detailRow(details, "分组", groupLabel(task.group_id));
    if (audio) detailRow(details, "原始音轨", audioDescription(task.source_codec, task.source_bitrate) || "未知");
    detailRow(details, "状态", statuses[task.status]);
    detailRow(details, "创建时间", date(task.created_at));
    detailRow(details, "结束时间", date(task.completed_at));
    if (task.playlist_title) detailRow(details, "合集", task.playlist_title);
    if (task.error_message) detailRow(details, "错误", task.error_message);
    content.replaceChildren(element("h3", "", task.video_title), details);
    if (task.files.length) {
      const files = element("ul");
      for (const file of task.files) files.append(element("li", null, `${file.height ? `${file.height}P · ` : ""}${file.file_path}`));
      content.append(element("strong", "", "保存文件"), files);
    }
  } catch (error) {
    content.textContent = error.message;
  }
}

$("close-dialog").addEventListener("click", () => $("task-dialog").close());

async function taskAction(task, action, trigger) {
  if (requests.has(task.id)) return;
  const messages = {cancel: "已请求取消任务", retry: "已创建重试任务", delete: "已删除历史记录", "open-folder": "已打开保存目录"};
  if (action === "delete" && !await askConfirm({
    title: "删除任务记录？",
    message: "删除后只会移除这条任务记录，资料库中的媒体和电脑中的文件都会保留。",
    confirmText: "删除记录",
  })) return;
  requests.add(task.id);
  trigger.disabled = true;
  try {
    if (action === "delete") await api(`/downloads/${task.id}`, "DELETE");
    else await api(`/downloads/${task.id}/${action}`, "POST");
    notify(messages[action]);
    if (action === "retry") {
      offsets.tasks = 0;
      location.hash = "tasks";
    }
  } catch (error) {
    notify(error.message, true);
  } finally {
    requests.delete(task.id);
    trigger.disabled = false;
    for (const control of document.querySelectorAll(`[data-control^="${task.id}-"]`)) control.disabled = false;
    reload();
  }
}

function selectableItems(view, items) {
  return items.filter((item) => view === "history" || !activeStatuses.has(item.status));
}

function syncSelection(view, items) {
  const state = selections[view];
  if (!state) return;
  state.items = items;
  const allowed = new Set(selectableItems(view, items).map((item) => item.id));
  for (const id of [...state.selected]) if (!allowed.has(id)) state.selected.delete(id);
}

function updateSelectionUI(view) {
  const state = selections[view];
  if (!state) return;
  const allowed = selectableItems(view, state.items);
  const allSelected = allowed.length > 0 && allowed.every((item) => state.selected.has(item.id));
  const edit = $(`${view}-edit`);
  edit.textContent = state.editing ? "完成" : "编辑";
  edit.disabled = state.busy || (!state.editing && state.items.length === 0);
  edit.setAttribute("aria-pressed", String(state.editing));
  $(`${view}-selection`).hidden = !state.editing;
  $(`${view}-selected-count`).textContent = `已选择 ${state.selected.size} 项`;
  const selectAll = $(`${view}-select-all`);
  selectAll.textContent = allSelected ? "取消全选" : "全选";
  selectAll.disabled = state.busy || allowed.length === 0;
  const remove = $(`${view}-delete-selected`);
  remove.disabled = state.busy || state.selected.size === 0;
  remove.textContent = state.busy ? "正在删除…" : `删除选中 (${state.selected.size})`;
  const move = $(`${view}-move-selected`);
  if (move) move.disabled = state.busy || state.selected.size === 0;
  if (view === "tasks") {
    $("tasks-selection-hint").textContent = state.items.some((item) => activeStatuses.has(item.status))
      ? "进行中的任务结束后才可批量移动分组或删除记录；其余记录可直接操作。" : "可选择当前列表中的任务记录进行批量移动或删除。";
  }
}

function renderSelection(view) {
  const state = selections[view];
  if (state) renderRows($(`${view}-list`), state.items, view);
}

function toggleEditing(view) {
  const state = selections[view];
  if (!state || state.busy) return;
  state.editing = !state.editing;
  state.selected.clear();
  renderSelection(view);
}

function toggleSelection(view, id) {
  const state = selections[view];
  if (!state || !state.editing || state.busy) return;
  if (!selectableItems(view, state.items).some((item) => item.id === id)) return;
  if (state.selected.has(id)) state.selected.delete(id);
  else state.selected.add(id);
  renderSelection(view);
}

function toggleSelectAll(view) {
  const state = selections[view];
  if (!state || !state.editing || state.busy) return;
  const allowed = selectableItems(view, state.items);
  const allSelected = allowed.length > 0 && allowed.every((item) => state.selected.has(item.id));
  state.selected = new Set(allSelected ? [] : allowed.map((item) => item.id));
  renderSelection(view);
}

function clearSelection(view) {
  selections[view]?.selected.clear();
}

async function bulkDelete(view) {
  const state = selections[view];
  if (!state || state.busy) return;
  const ids = [...state.selected];
  if (!ids.length) return;
  const confirmed = await askConfirm({
    title: view === "tasks" ? "删除任务记录？" : "删除媒体文件？",
    message: view === "tasks"
      ? `确定删除选中的 ${ids.length} 条任务记录？资料库中的媒体和电脑中的文件都会保留。`
      : `确定删除选中的 ${ids.length} 个媒体文件？将同时移除对应的资料库记录，删除后无法恢复。`,
    confirmText: view === "tasks" ? "删除记录" : "删除文件",
  });
  if (!confirmed) return;
  state.busy = true;
  renderSelection(view);
  try {
    const result = await api(`/${view === "tasks" ? "downloads" : "library"}/batch-delete`, "POST", {ids});
    const failed = Array.isArray(result.failed) ? result.failed : [];
    const succeeded = new Set(Array.isArray(result.deleted_ids) ? result.deleted_ids : []);
    for (const id of succeeded) state.selected.delete(id);
    if (failed.length) {
      state.selected = new Set(failed.map((item) => item.id));
      notify(`已删除 ${result.deleted || 0} 条，${failed.length} 条未能删除：${failed[0].detail || "未知错误"}`, true);
    } else {
      state.editing = false;
      state.selected.clear();
      notify(`已删除 ${result.deleted ?? ids.length} ${view === "tasks" ? "条任务记录" : "个媒体文件"}`);
    }
  } catch (error) {
    notify(error.message, true);
  } finally {
    state.busy = false;
    renderSelection(view);
    reload();
    loadGroups().catch(() => {});
  }
}

async function bulkMoveGroup(view) {
  const state = selections[view];
  if (!state || state.busy) return;
  const ids = [...state.selected];
  if (!ids.length) return;
  const target = $(`${view}-move-group`).value || null;
  const endpoint = view === "tasks" ? "downloads" : "library";
  state.busy = true;
  renderSelection(view);
  try {
    const result = await api(`/${endpoint}/move-group`, "POST", {ids, group_id: target});
    const updated = Number(result.updated || 0);
    const updatedIds = new Set(Array.isArray(result.updated_ids) ? result.updated_ids : []);
    if (updated === ids.length) {
      state.selected.clear();
      state.editing = false;
      notify(`已移动 ${updated} 项到「${groupLabel(target)}」`);
    } else {
      state.selected = new Set(ids.filter((id) => !updatedIds.has(id)));
      notify(`已移动 ${updated} 项，${ids.length - updated} 项未能移动`, true);
    }
    await loadGroups();
  } catch (error) {
    notify(error.message, true);
  } finally {
    state.busy = false;
    renderSelection(view);
    reload();
  }
}

function taskRow(task, view) {
  const row = element("article", "task-row");
  const selection = selections[view];
  const editing = Boolean(selection?.editing);
  const selected = Boolean(editing && selection.selected.has(task.id));
  const selectable = view !== "tasks" || !activeStatuses.has(task.status);
  if (editing) row.classList.add("selecting");
  if (selected) row.classList.add("selected");
  const body = element("div", "task-body");
  const title = element("button", "link-button", task.video_title);
  title.type = "button";
  title.classList.add("task-title");
  title.dataset.control = `${task.id}-details`;
  title.addEventListener("click", () => {
    if (editing && selectable) toggleSelection(view, task.id);
    else showDetails(task.id);
  });
  const audio = task.media_type === "audio";
  const details = [audio ? `音频 · ${task.output_format.toUpperCase()}` : `视频 · ${qualityLabels[task.quality]}`,
    task.uploader, task.playlist_url ? `合集 · 已保存 ${task.finished_files} 个` : null].filter(Boolean);
  const taskMeta = element("p", "video-meta");
  taskMeta.append(element("span", "", platform(task.platform)));
  taskMeta.append(element("span", "badge group", groupLabel(task.group_id)));
  if (details.length) taskMeta.append(element("span", "", ` · ${details.join(" · ")}`));
  body.append(title, taskMeta);
  const active = activeStatuses.has(task.status);
  if (active && ["downloading", "processing"].includes(task.status)) {
    const progress = element("progress");
    const runtime = [];
    progress.max = 100;
    const converting = audio && task.status === "processing";
    progress.setAttribute("aria-label", converting ? "转换进度" : "下载进度");
    const percent = converting ? task.conversion_progress : task.total_bytes || task.progress > 0 ? task.progress : null;
    if (percent != null) {
      progress.value = percent;
      runtime.push(`${Math.floor(percent)}%`);
    }
    if (task.speed != null) runtime.push(`${formatBytes(task.speed)}/s`);
    if (task.eta != null) runtime.push(`剩余 ${clock(task.eta)}`);
    const progressLine = element("div", "progress-line");
    progressLine.append(progress, element("span", "", runtime.join(" · ")));
    if (!converting && task.total_bytes > 0) {
      const downloaded = task.downloaded_bytes != null ? `${formatBytes(task.downloaded_bytes)} / ` : "";
      progressLine.append(element("span", "progress-size", `${downloaded}${formatBytes(task.total_bytes)}`));
    }
    body.append(progressLine);
  }
  if (task.error_message) body.append(element("p", "task-error", task.error_message));
  const actions = element("div", "task-actions");
  const statusLabel = audio && task.status === "processing" ?
    (task.phase === "metadata" ? "写入标签" : "转换格式") : statuses[task.status];
  actions.append(element("span", `badge ${task.status}`, statusLabel));
  const addAction = (label, action, glyph) => {
    const control = button(label, (event) => taskAction(task, action, event.currentTarget), {disabled: requests.has(task.id)});
    control.classList.add("task-control");
    control.replaceChildren(icon(glyph), element("span", "action-label", label));
    control.setAttribute("aria-label", label);
    control.dataset.tooltip = label;
    control.dataset.control = `${task.id}-${action}`;
    actions.append(control);
  };
  if (!editing) {
    if (view !== "home" && active) addAction("取消", "cancel", "close");
    if (view !== "home" && retryable.has(task.status)) addAction("重试", "retry", "refresh");
    if (view !== "home" && task.file_path) addAction("打开目录", "open-folder", "folder");
    if (view === "tasks" && !active) addAction("删除记录", "delete", "trash");
  }
  if (editing) {
    const checkbox = element("input", "select-check");
    checkbox.type = "checkbox";
    checkbox.checked = selected;
    checkbox.disabled = selection.busy || !selectable;
    checkbox.dataset.control = `${task.id}-select`;
    checkbox.setAttribute("aria-label", `选择 ${task.video_title}`);
    if (!selectable) checkbox.title = "进行中的任务结束后才可删除其记录";
    checkbox.addEventListener("change", () => toggleSelection(view, task.id));
    row.append(checkbox);
  }
  row.append(cover(task), body, actions);
  return row;
}

async function showMediaDetails(id) {
  const dialog = $("task-dialog");
  const content = $("dialog-content");
  $("dialog-title").textContent = "媒体详情";
  content.textContent = "正在加载…";
  dialog.showModal();
  try {
    const item = await api(`/library/${id}`);
    const list = element("dl");
    const source = element("a", "text-link", "打开原始链接");
    source.href = item.source_url;
    source.target = "_blank";
    source.rel = "noopener noreferrer";
    detailRow(list, "来源", source);
    detailRow(list, "来源 ID", item.source_id);
    detailRow(list, "创作者", item.creator);
    if (item.album) detailRow(list, "专辑", item.album);
    detailRow(list, "时长", item.duration == null ? "—" : clock(item.duration));
    detailRow(list, "输出格式", item.file_format.toUpperCase());
    if (item.media_type === "audio") detailRow(list, "原始音轨", audioDescription(item.source_codec, item.source_bitrate) || "未知");
    detailRow(list, "文件大小", item.file_size == null ? "—" : formatBytes(item.file_size));
    detailRow(list, "下载时间", date(item.created_at));
    detailRow(list, "文件位置", item.file_path);
    detailRow(list, "分组", groupLabel(item.group_id));
    content.replaceChildren(element("h3", "", item.title || "未命名媒体"), list);
  } catch (error) {
    content.textContent = error.message;
  }
}

function showMediaEditor(item) {
  const dialog = $("task-dialog");
  const content = $("dialog-content");
  $("dialog-title").textContent = "编辑媒体资料";
  const form = element("form", "media-editor");
  const titleLabel = element("label", "", "标题");
  const titleInput = element("input");
  titleInput.value = item.title || "";
  titleInput.required = true;
  titleInput.maxLength = 200;
  titleLabel.append(titleInput);
  const creatorLabel = element("label", "", "创作者");
  const creatorInput = element("input");
  creatorInput.value = item.creator || "";
  creatorInput.maxLength = 200;
  creatorLabel.append(creatorInput);
  const groupLabelNode = element("label", "", "分组");
  const groupSelect = element("select");
  fillGroupSelect(groupSelect);
  groupSelect.value = item.group_id || "";
  groupLabelNode.append(groupSelect);
  const error = element("p", "field-error");
  error.id = "media-editor-error";
  error.hidden = true;
  const actions = element("div", "dialog-actions");
  const cancel = element("button", "button secondary", "取消");
  cancel.type = "button";
  cancel.addEventListener("click", () => dialog.close());
  const save = element("button", "button primary", "保存修改");
  save.type = "submit";
  actions.append(cancel, save);
  form.append(titleLabel, creatorLabel, groupLabelNode, error, actions);
  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    save.disabled = true;
    showError("media-editor-error");
    try {
      await api(`/library/${item.id}`, "PATCH", {
        title: titleInput.value.trim(),
        creator: creatorInput.value.trim(),
        group_id: groupSelect.value || null,
      });
      notify("已保存媒体资料");
      dialog.close();
      await loadGroups().catch(() => {});
      reload();
    } catch (failure) {
      showError("media-editor-error", failure.message);
    } finally {
      save.disabled = false;
    }
  });
  content.replaceChildren(form);
  if (!dialog.open) dialog.showModal();
}

async function renderGroupManager() {
  const content = $("dialog-content");
  let data;
  try {
    const result = await api("/groups");
    groups = result.items;
    groupRevision += 1;
    syncGroupControls();
    renderCachedLists();
    data = result.items;
  } catch (error) {
    content.textContent = error.message;
    return;
  }
  const wrapper = element("div", "group-manager");
  const createForm = element("form", "group-create");
  const createInput = element("input");
  createInput.placeholder = "新分组名称（最多 40 字）";
  createInput.maxLength = 40;
  createInput.required = true;
  createInput.setAttribute("aria-label", "新分组名称");
  const createButton = element("button", "button primary", "新建分组");
  createButton.type = "submit";
  createForm.append(createInput, createButton);
  const error = element("p", "field-error");
  error.id = "group-manager-error";
  error.hidden = true;
  createForm.addEventListener("submit", async (event) => {
    event.preventDefault();
    createButton.disabled = true;
    showError("group-manager-error");
    try {
      await api("/groups", "POST", {name: createInput.value});
      notify("已创建分组");
      await loadGroups();
      await renderGroupManager();
      reload();
    } catch (failure) {
      showError("group-manager-error", failure.message);
      createButton.disabled = false;
    }
  });
  const list = element("div", "group-list");
  if (!data.length) list.append(emptyState("还没有分组", "输入名称创建一个分组，用于整理任务和资料库。", "folder"));
  for (const group of data) {
    const row = element("div", "group-item");
    const fields = element("div", "group-item-main");
    const nameInput = element("input");
    nameInput.value = group.name;
    nameInput.maxLength = 40;
    nameInput.setAttribute("aria-label", "分组名称");
    fields.append(nameInput, element("span", "video-meta", `任务 ${group.task_count} · 媒体 ${group.media_count}`));
    const actions = element("div", "group-item-actions");
    const save = button("保存名称", async () => {
      save.disabled = true;
      showError("group-manager-error");
      try {
        await api(`/groups/${group.id}`, "PATCH", {name: nameInput.value});
        notify("已更新分组名称");
        await loadGroups();
        await renderGroupManager();
        reload();
      } catch (failure) {
        showError("group-manager-error", failure.message);
        save.disabled = false;
      }
    }, {style: "secondary"});
    const remove = button("删除", async () => {
      if (!await askConfirm({
        title: "删除分组？",
        message: `删除分组「${group.name}」？其中的任务和媒体不会被删除，将变为未分组。`,
        confirmText: "删除分组",
      })) return;
      remove.disabled = true;
      showError("group-manager-error");
      try {
        await api(`/groups/${group.id}`, "DELETE");
        notify("已删除分组");
        await loadGroups();
        await renderGroupManager();
        reload();
      } catch (failure) {
        showError("group-manager-error", failure.message);
        remove.disabled = false;
      }
    }, {style: "danger"});
    actions.append(save, remove);
    row.append(fields, actions);
    list.append(row);
  }
  wrapper.append(createForm, error, list);
  content.replaceChildren(wrapper);
}

async function openGroupManager() {
  const dialog = $("task-dialog");
  $("dialog-title").textContent = "分组管理";
  $("dialog-content").textContent = "正在加载…";
  if (!dialog.open) dialog.showModal();
  await renderGroupManager();
}

async function mediaAction(id, action, control) {
  if (action === "delete" && !await askConfirm({
    title: "删除本地文件？",
    message: "将同时删除这条媒体的资料库记录和电脑中的本地文件，删除后无法恢复。",
    confirmText: "删除文件",
  })) return;
  control.disabled = true;
  try {
    if (action === "delete") await api(`/library/${id}`, "DELETE");
    else await api(`/library/${id}/${action}`, "POST");
    if (action === "redownload") {
      notify("已加入下载队列");
      offsets.tasks = 0;
      location.hash = "tasks";
    } else if (action === "delete") notify("已删除媒体文件");
  } catch (error) { notify(error.message, true); }
  finally { control.disabled = false; reload(); }
}

function libraryCard(item) {
  const selection = selections.history;
  const editing = selection.editing;
  const selected = editing && selection.selected.has(item.id);
  const card = element("article", `library-card ${item.media_type}${editing ? " selecting" : ""}${selected ? " selected" : ""}`);
  const title = element("button", "link-button task-title", item.title || "未命名媒体");
  title.type = "button";
  title.dataset.control = `${item.id}-details`;
  title.addEventListener("click", () => {
    if (editing) toggleSelection("history", item.id);
    else showMediaDetails(item.id);
  });
  const info = element("div", "library-info");
  const labels = element("div", "library-labels");
  labels.append(element("span", "badge platform", platform(item.platform) || "其他"),
    element("span", "badge", item.file_format.toUpperCase()),
    element("span", "badge group", groupLabel(item.group_id)));
  info.append(labels, title, element("p", "video-meta", [item.creator, date(item.created_at)].filter(Boolean).join(" · ")));
  let actions = null;
  if (editing) {
    const checkbox = element("input", "select-check");
    checkbox.type = "checkbox";
    checkbox.checked = selected;
    checkbox.disabled = selection.busy;
    checkbox.dataset.control = `${item.id}-select`;
    checkbox.setAttribute("aria-label", `选择 ${item.title || "未命名媒体"}`);
    checkbox.addEventListener("change", () => toggleSelection("history", item.id));
    card.append(checkbox);
  } else {
    actions = element("div", "task-actions library-actions");
    for (const [label, action, glyph] of [["编辑", "edit", "settings"], ["目录", "open-folder", "folder"], ["重新下载", "redownload", "refresh"], ["删除", "delete", "trash"]]) {
      if (action === "redownload" && item.source_url.startsWith("local:")) continue;
      const control = button(label, (event) => action === "edit" ? showMediaEditor(item) : mediaAction(item.id, action, event.currentTarget), {glyph});
      control.dataset.control = `${item.id}-${action}`;
      actions.append(control);
    }
  }
  card.append(cover(item), info);
  if (actions) card.append(actions);
  return card;
}

function renderRows(node, items, view) {
  if (selections[view]) syncSelection(view, items);
  updateSelectionUI(view);
  node.setAttribute("aria-busy", "false");
  const state = selections[view];
  const selectionKey = state ? `${state.editing ? "edit" : "view"}:${state.busy ? "busy" : ""}:${[...state.selected].sort().join(",")}` : "";
  const snapshot = `${JSON.stringify(items)}|${selectionKey}|${groupRevision}`;
  if (node.dataset.snapshot === snapshot) return;
  node.dataset.snapshot = snapshot;
  const focused = node.contains(document.activeElement) ? document.activeElement.dataset.control : null;
  if (items.length) node.replaceChildren(...items.map((item) => view === "history" ? libraryCard(item) : taskRow(item, view)));
  else {
    const message = view === "history" ? ["没有匹配的媒体", "下载完成的视频和音频会出现在这里。"] :
      ["暂无下载任务", "解析视频链接并开始下载后，任务会显示在这里。"];
    node.replaceChildren(emptyState(...message));
  }
  if (focused) [...node.querySelectorAll("[data-control]")].find((control) => control.dataset.control === focused)?.focus({preventScroll: true});
}

function pagination(view, total) {
  const node = $(`${view}-pagination`);
  const offset = offsets[view];
  const snapshot = `${offset}:${total}`;
  if (node.dataset.snapshot === snapshot) return;
  node.dataset.snapshot = snapshot;
  node.hidden = total <= limit && offset === 0;
  const navigate = (step) => {
    clearSelection(view);
    renderSelection(view);
    offsets[view] += step * limit;
    reload();
  };
  const label = `第 ${Math.floor(offset / limit) + 1} / ${Math.max(1, Math.ceil(total / limit))} 页`;
  node.replaceChildren(button("上一页", () => navigate(-1), {disabled: offset === 0}), element("span", "", label),
    button("下一页", () => navigate(1), {disabled: offset + limit >= total}));
}

async function refresh() {
  const view = page;
  const epoch = requestEpoch;
  if (activeRequest === epoch) return;
  activeRequest = epoch;
  const node = $(view === "home" ? "recent-list" : `${view}-list`);
  const query = new URLSearchParams({limit: view === "home" ? "4" : view === "settings" ? "1" : String(limit)});
  if (view === "tasks") {
    if ($("task-type").value) query.set("media_type", $("task-type").value);
    const status = $("task-status").value;
    if (status === "active") query.set("scope", "active");
    else if (status) query.set("status", status);
    const group = $("task-group").value;
    if (group === "__ungrouped") query.set("ungrouped", "true");
    else if (group) query.set("group_id", group);
  }
  if (view === "history") {
    for (const [field, id] of [["platform","history-platform"], ["media_type","library-type"], ["file_format","library-format"], ["sort","library-sort"], ["q","library-query"]]) {
      if ($(id).value) query.set(field, $(id).value);
    }
    const group = $("history-group").value;
    if (group === "__ungrouped") query.set("ungrouped", "true");
    else if (group) query.set("group_id", group);
  }
  if (offsets[view]) query.set("offset", String(offsets[view]));
  try {
    const data = await api(`/${view === "history" ? "library" : "downloads"}?${query}`);
    if (epoch !== requestEpoch) return;
    connection(true);
    if (data.counts) {
      $("active-number").textContent = data.counts.active;
      $("completed-number").textContent = data.counts.completed;
      $("nav-count").hidden = !data.counts.active;
      $("nav-count").textContent = data.counts.active;
    }
    if (data.formats) syncFormats(data.formats);
    if (!node) return;
    if (view === "home") recentItems = data.items;
    if (offsets[view] && offsets[view] >= data.total) {
      offsets[view] = Math.max(0, Math.ceil(data.total / limit) - 1) * limit;
      reload();
      return;
    }
    renderRows(node, data.items, view);
    if (view !== "home") {
      $(view === "tasks" ? "task-total" : "history-total").textContent = `共 ${data.total} 条记录`;
      pagination(view, data.total);
    }
  } catch (error) {
    if (epoch !== requestEpoch) return;
    if (error.transient) {
      connection(false);
      if (node && node.dataset.snapshot !== "offline") {
        node.dataset.snapshot = "offline";
        node.setAttribute("aria-busy", "false");
        node.replaceChildren(emptyState("服务未连接", error.message, "link"));
      }
    } else {
      notify(error.message, true);
    }
  } finally {
    if (activeRequest === epoch) activeRequest = null;
  }
}

function syncFormats(formats) {
  const field = $("library-format");
  const snapshot = formats.join(",");
  if (field.dataset.formats === snapshot) return;
  const selected = field.value;
  const options = [...new Set([...formats, selected].filter(Boolean))];
  field.replaceChildren(new Option("全部格式", ""), ...options.map((format) => new Option(format.toUpperCase(), format)));
  field.value = selected;
  field.dataset.formats = snapshot;
}

function reload() {
  requestEpoch += 1;
  refresh();
}

function setSettings(settings, fill = false) {
  latestSettings = settings;
  $("quality-value").textContent = mediaMode === "audio" ? settings.default_audio_format?.toUpperCase() : qualityLabels[settings.default_quality];
  if (fill) {
    $("download-dir").value = settings.download_dir;
    $("audio-dir").value = settings.audio_dir;
    $("default-quality").value = settings.default_quality;
    $("max-concurrent").value = settings.max_concurrent;
    const kib = settings.rate_limit_kib || 0;
    const unit = kib > 0 && kib < 1024 ? 1 : 1024;
    $("rate-unit").value = String(unit);
    $("rate-limit").max = 1048576 / unit;
    $("rate-limit").value = kib / unit;
    $("default-video-format").value = settings.default_video_format;
    $("default-audio-format").value = settings.default_audio_format;
    $("default-audio-quality").value = settings.default_audio_quality;
    $("preferences").disabled = false;
  }
}

async function loadPreferences() {
  $("preferences").disabled = true;
  try {
    setSettings(await api("/settings"), true);
    showError("settings-error");
  }
  catch (error) { showError("settings-error", error.message); }
}

async function loadSystem() {
  $("check-system").disabled = true;
  try {
    const system = await api("/system/status");
    $("app-version").textContent = `v${system.version}`;
    const values = [["yt-dlp", system.yt_dlp.version || "未安装", system.yt_dlp.available ? "available" : "unavailable"],
      ["FFmpeg", system.ffmpeg.version || "未安装或不可用", system.ffmpeg.available ? "available" : "warning"],
      ["软件版本", `v${system.version}`], ["SQLite 数据库", system.database_path]];
    $("environment").replaceChildren(...values.map(([label, value, status]) => {
      const row = element("div", "environment-row");
      row.append(element("span", "", label), element("span", status ? `environment-state ${status}` : "", value));
      return row;
    }));
  } catch (error) {
    $("environment").textContent = error.message;
  } finally {
    $("check-system").disabled = false;
  }
}

$("check-system").addEventListener("click", () => {
  loadSystem();
  if ($("preferences").disabled) loadPreferences();
});

function bindFolderPickers() {
  const desktop = window.chrome?.webview;
  if (!desktop || !window.mediaCollectorFolderPicker) return;
  const buttons = [...document.querySelectorAll("[data-folder-for]")];
  let pending;

  function finish() {
    for (const button of buttons) button.disabled = false;
    pending = null;
  }

  for (const button of buttons) {
    const input = $(button.dataset.folderFor);
    button.hidden = false;
    button.addEventListener("click", () => {
      if (pending) return;
      pending = {input, id: crypto.randomUUID()};
      for (const control of buttons) control.disabled = true;
      try {
        desktop.postMessage({type: "video-collector.choose-folder", id: pending.id, field: input.id, path: input.value});
      } catch {
        finish();
        showError("settings-error", "无法打开目录选择器，请重试或手动输入目录。");
      }
    });
  }

  desktop.addEventListener("message", ({data}) => {
    if (!pending || data?.type !== "video-collector.folder-result" || data.id !== pending.id) return;
    if (typeof data.path === "string") {
      pending.input.value = data.path;
      notify("已选择目录，保存设置后生效");
    } else if (data.error) {
      showError("settings-error", "无法打开目录选择器，请重试或手动输入目录。");
    }
    finish();
  });
}

bindFolderPickers();

$("rate-unit").onchange = () => {
  $("rate-limit").max = 1048576 / Number($("rate-unit").value);
};
$("library-sync").onclick = async () => {
  $("library-sync").disabled = true;
  try {
    const result = await api("/library/sync", "POST");
    offsets.history = 0;
    reload();
    notify(result.added ? `已补录 ${result.added} 条本地媒体记录` : "未发现需要补录的媒体");
  } catch (error) { notify(error.message, true); }
  finally { $("library-sync").disabled = false; }
};

$("settings-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  $("save-settings").disabled = true;
  showError("settings-error");
  try {
    const rate = $("rate-limit").valueAsNumber * Number($("rate-unit").value);
    if (rate > 0 && rate < 1) throw new Error("最低限速为 1 KiB/s，填 0 可关闭限速。");
    setSettings(await api("/settings", "PUT", {rate_limit_kib: Math.round(rate), download_dir: $("download-dir").value, audio_dir: $("audio-dir").value,
      default_quality: $("default-quality").value, max_concurrent: $("max-concurrent").valueAsNumber,
      default_video_format: $("default-video-format").value, default_audio_format: $("default-audio-format").value,
      default_audio_quality: $("default-audio-quality").value}), true);
    notify("设置已保存");
  } catch (error) {
    showError("settings-error", error.message);
  } finally {
    $("save-settings").disabled = false;
  }
});

function route() {
  const hash = location.hash.slice(1);
  const previousPage = page;
  page = Object.hasOwn(pages, hash) ? hash : "home";
  for (const section of document.querySelectorAll("[data-page]")) section.hidden = section.dataset.page !== page;
  if (page !== previousPage) {
    for (const view of Object.keys(selections)) {
      selections[view].editing = false;
      selections[view].selected.clear();
      updateSelectionUI(view);
    }
    pageTransition?.cancel();
    if (!document.documentElement.hasAttribute("data-desktop-boot") &&
        !window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
      pageTransition = $(`${page}-page`).animate([
        {opacity: 0, transform: "translateY(10px)"},
        {opacity: 1, transform: "translateY(0)"},
      ], {duration: 210, easing: "cubic-bezier(0.2, 0.65, 0.3, 1)"});
    }
  }
  for (const link of document.querySelectorAll("[data-nav]")) {
    if (link.dataset.nav === page) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  }
  $("breadcrumb").textContent = pages[page];
  document.title = `${pages[page]} · Media Collector`;
  if (page === "settings") {
    showError("settings-error");
    loadPreferences();
    loadSystem();
  }
  reload();
}

for (const view of ["tasks", "history"]) {
  $(`${view}-edit`).addEventListener("click", () => toggleEditing(view));
  $(`${view}-select-all`).addEventListener("click", () => toggleSelectAll(view));
  $(`${view}-move-selected`).addEventListener("click", () => bulkMoveGroup(view));
  $(`${view}-delete-selected`).addEventListener("click", () => bulkDelete(view));
}
for (const id of ["home-manage-groups", "tasks-manage-groups", "history-manage-groups"]) {
  $(id).addEventListener("click", openGroupManager);
}
for (const id of ["task-type", "task-status", "task-group", "history-platform", "library-type", "library-format", "library-sort", "history-group"]) {
  const view = id.startsWith("task-") ? "tasks" : "history";
  $(id).addEventListener("change", () => {
    clearSelection(view);
    renderSelection(view);
    offsets[view] = 0;
    reload();
  });
}
let searchTimer;
$("library-query").addEventListener("input", () => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    clearSelection("history");
    renderSelection("history");
    offsets.history = 0;
    reload();
  }, 250);
});
window.addEventListener("hashchange", route);
route();
loadGroups().catch(() => {});
if (page !== "settings") {
  api("/settings").then((settings) => setSettings(settings)).catch(() => {});
  loadSystem();
}
document.addEventListener("visibilitychange", () => { if (!document.hidden) refresh(); });
async function pollRefresh() {
  try { if (!document.hidden) await refresh(); }
  catch (error) { if (error && error.message) connection(false); }
  finally { setTimeout(pollRefresh, document.hidden ? 5000 : 1000); }
}
pollRefresh();

let accountRevision = 0, accountState = "guest";
function openBiliLogin() {
  $("bili-summary").hidden = true;
  $("bili-title").textContent = "登录 B 站";
  const form = document.createElement("iframe");
  form.title = "扫码、短信验证码或密码登录";
  form.src = "/assets/bili/index.html?v=5";
  $("bili-panel").replaceChildren(form);
}
async function updateBili(logout = false) {
  const rev = ++accountRevision;
  try {
    const info = logout ? await api("/bili/logout", "POST") : await api("/bili/status");
    if (rev !== accountRevision) return;
    accountState = info.state;
    const label = {guest:"未登录", expired:"登录已失效，请重新登录",
      offline:"暂时无法验证账号，请检查网络后刷新", active:info.name + (info.vip ? " · 大会员" : " · 已登录")}[info.state];
    $("bili-state").textContent = label;
    $("account-status").textContent = "B 站 · " + label;
    $("bili-account").textContent = info.state === "guest" ? "登录 B 站" : "管理账号";
    $("bili-logout").hidden = info.state === "guest";
    if (logout) {
      if (currentVideo?.platform === "Bilibili") clearPreview();
      $("bili-dialog").close();
    }
  } catch (error) {
    if (rev !== accountRevision) return;
    $("bili-state").textContent = error.message;
    $("account-status").textContent = error.message;
  }
}
$("bili-account").onclick = () => {
  $("bili-dialog").showModal();
  if (accountState === "guest") openBiliLogin();
  else updateBili();
};
$("bili-dialog").onclose = () => {
  $("bili-dialog").classList.remove("verifying");
  $("bili-panel").replaceChildren();
  $("bili-summary").hidden = false;
  $("bili-title").textContent = "B 站账号";
};
window.addEventListener("message", event => {
  const form = $("bili-panel").firstElementChild;
  if (!form || event.source !== form.contentWindow || event.origin !== location.origin) return;
  if (event.data === "collector-verify-start" || event.data === "collector-verify-end") {
    $("bili-dialog").classList.toggle("verifying", event.data === "collector-verify-start");
    return;
  }
  if (event.data !== "collector-signed-in") return;
  $("bili-dialog").close();
  if (currentVideo?.platform === "Bilibili") clearPreview();
  accountState = "offline";
  $("account-status").textContent = "正在验证账号…";
  updateBili();
});
$("bili-close").onclick = () => $("bili-dialog").close();
$("bili-login").onclick = openBiliLogin;
$("bili-refresh").onclick = () => updateBili();
$("bili-logout").onclick = () => updateBili(true);
updateBili();
