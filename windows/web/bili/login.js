"use strict";
const $ = id => document.getElementById(id);
const android = location.hostname === "appassets.androidplatform.net";
if (parent !== window) document.body.classList.add("embedded");
let sequence = 0, mode = "qr", version = 0, timer, checking, phoneKey, cooldown = 0;
const pending = new Map();
function notice(text, error = false) {
  $("notice").textContent = text;
  $("notice").classList.toggle("error", error);
}
const native = android && new Promise(resolve => {
  addEventListener("message", function init(event) {
    if (event.data !== "collector" || !event.ports[0] || event.source) return;
    removeEventListener("message", init);
    const port = event.ports[0];
    port.onmessage = response => {
      const {id, result} = JSON.parse(response.data);
      pending.get(id)?.(result);
    };
    resolve(port);
  });
});
async function call(action, fields = {}) {
  let data;
  if (android) {
    const port = await native;
    const id = ++sequence;
    data = await new Promise(resolve => {
      const timeout = setTimeout(() => {
        pending.delete(id);
        resolve({detail:"连接超时，请重试。"});
      }, 16000);
      pending.set(id, result => { clearTimeout(timeout); pending.delete(id); resolve(result); });
      port.postMessage(JSON.stringify({id, action, fields}));
    });
  } else {
    const res = await fetch("/api/bili/login/" + action, {method:"POST",
      headers:{"Content-Type":"application/json","X-Collector-Login":"1"}, body:JSON.stringify(fields)});
    data = await res.json();
    if (!res.ok && !data.detail) throw Error("暂时无法登录，请重试。");
  }
  if (data.detail) throw Error(data.detail);
  if (data.success) {
    notice("已登录");
    parent.postMessage("collector-signed-in", location.origin);
  }
  return data;
}
function draw(url) {
  const link = new URL(url);
  if (link.protocol !== "https:" || !link.hostname.endsWith(".bilibili.com")) throw Error("二维码地址异常。");
  const qr = qrcode(0, "M");
  qr.addData(url);
  qr.make();
  const n = qr.getModuleCount(), c = $("image");
  c.width = c.height = (n + 8) * 6;
  const ctx = c.getContext("2d");
  ctx.fillStyle = "#151621";
  for (let y=0; y<n; y++) for (let x=0; x<n; x++)
    if (qr.isDark(y,x)) ctx.fillRect((x+4)*6,(y+4)*6,6,6);
  c.hidden = false;
  $("empty").hidden = true;
}
function blank(label) {
  $("image").hidden = true;
  $("empty").hidden = false;
  $("empty").textContent = label;
}
async function refresh() {
  const run = ++version;
  clearTimeout(timer);
  blank("正在获取二维码…");
  notice("");
  $("renew").disabled = true;
  try {
    const {url, qrcode_key} = await call("qr");
    if (run !== version) return;
    if (!url || !qrcode_key) throw Error("未获取到二维码，请重试。");
    draw(url);
    notice("请用哔哩哔哩客户端扫码");
    const until = Date.now() + 180000;
    async function poll() {
      if (run !== version) return;
      try {
        const {code, success} = await call("poll", {qrcode_key});
        if (run !== version || success) return;
        if (code === 86038 || Date.now() >= until) {
          blank("二维码已过期");
          return notice("请刷新后重新扫码。");
        }
        if (code === 86090) notice("扫码成功，请在手机上确认。");
        else if (code !== 86101) throw Error("扫码状态异常，请刷新二维码。");
        timer = setTimeout(poll, 2000);
      } catch (e) {
        if (run === version) { blank("二维码不可用"); notice(e.message, true); }
      }
    }
    timer = setTimeout(poll, 2000);
  } catch (e) {
    if (run === version) { blank("二维码加载失败"); notice(e.message, true); }
  } finally { if (run === version) $("renew").disabled = false; }
}
async function challenge() {
  notice("正在获取安全验证…");
  const {token, geetest} = await call("captcha");
  if (!token || !geetest?.gt || !geetest.challenge) throw Error("暂不支持此验证方式，请使用扫码。");
  const frame = document.createElement("iframe");
  frame.setAttribute("sandbox", "allow-scripts allow-forms");
  frame.title = "极验安全验证";
  frame.src = "check.html";
  return new Promise((resolve, reject) => {
    function fit() {
      if (parent === window) return;
      const width = $("verify").clientWidth;
      const height = $("verify").clientHeight - $("cancel").offsetHeight;
      if (height <= 0 || width <= 0) return;
      // Keep enough layout space for the provider's fixed-size challenge even at high DPI.
      const scale = Math.min(1, width / 388, height / 492);
      frame.style.flex = "none";
      frame.style.width = Math.floor(width / scale) + "px";
      frame.style.height = Math.floor(height / scale) + "px";
      frame.style.transformOrigin = "top left";
      frame.style.transform = "scale(" + scale + ")";
    }
    const deadline = setTimeout(() => finish("验证超时，请重试。"), 100000);
    function finish(message, proof) {
      clearTimeout(deadline);
      removeEventListener("message", receive);
      removeEventListener("resize", fit);
      frame.remove();
      if (parent !== window) parent.postMessage("collector-verify-end", location.origin);
      $("verify").hidden = true;
      if (message) reject(Error(message));
      else resolve({token, challenge:proof.geetest_challenge, validate:proof.geetest_validate, seccode:proof.geetest_seccode});
    }
    function receive(event) {
      if (event.source !== frame.contentWindow) return;
      const data = event.data || {};
      if (data.ready) return frame.contentWindow.postMessage({gt:geetest.gt,challenge:geetest.challenge}, "*");
      if (data.closed) return finish("已取消验证。");
      if (data.error) return finish("安全验证加载失败，请重试或扫码登录。");
      const p = data.proof;
      if (p?.geetest_challenge && p.geetest_validate && p.geetest_seccode) finish(null, p);
    }
    $("cancel").onclick = () => finish("已取消验证。");
    addEventListener("message", receive);
    $("verify").hidden = false;
    $("verify").append(frame);
    if (parent !== window) {
      parent.postMessage("collector-verify-start", location.origin);
      addEventListener("resize", fit);
      fit();
    }
  });
}
function phone() {
  const cid = $("cid").value.trim().replace(/^\+/, ""), tel = $("tel").value.trim();
  if (!/^[1-9]\d{0,3}$/.test(cid) || !/^\d{5,16}$/.test(tel) || (cid === "86" && !/^1\d{10}$/.test(tel)))
    throw Error("请检查区号和手机号码。");
  return {cid,tel};
}
function tick() {
  const seconds = Math.ceil((cooldown - Date.now())/1000);
  $("send").disabled = checking || seconds > 0;
  $("send").textContent = seconds > 0 ? seconds + " 秒后重发" : "获取验证码";
}
async function submit(action) {
  if (checking) return;
  checking = true;
  const inputs = document.querySelectorAll("form input, form button, nav button");
  inputs.forEach(el => el.disabled = true);
  try {
    if (action === "send") {
      const number = phone();
      const proof = await challenge();
      notice("正在发送…");
      const data = await call("send", {...number,...proof});
      if (!data.captcha_key) throw Error("未能发送短信，请稍后重试。");
      phoneKey = {...number, captcha_key:data.captcha_key};
      cooldown = Date.now() + 60000;
      notice("已发送，请查看短信。");
    } else if (action === "sms") {
      const {cid,tel} = phone(), code = $("code").value.trim();
      if (phoneKey?.cid !== cid || phoneKey.tel !== tel) throw Error("请先获取当前号码的验证码。");
      if (!/^\d{4,8}$/.test(code)) throw Error("请检查短信验证码。");
      $("code").value = "";
      notice("正在登录…");
      await call("sms", {...phoneKey,code});
    } else {
      const username = $("name").value.trim();
      if (!username || !$("secret").value) throw Error("请填写账号和密码。");
      const proof = await challenge();
      notice("正在登录…");
      const {key, hash} = await call("key");
      if (!key?.includes("BEGIN PUBLIC KEY") || typeof hash !== "string") throw Error("未获取到有效公钥。");
      const rsa = new JSEncrypt();
      rsa.setPublicKey(key);
      const password = rsa.encrypt(hash + $("secret").value);
      $("secret").value = "";
      if (!password) throw Error("密码加密失败，请检查输入。");
      await call("password", {username,password,...proof});
    }
  } catch (e) { notice(e.message, true); }
  finally {
    if (action === "password") $("secret").value = "";
    checking = false;
    inputs.forEach(el => el.disabled = false);
    tick();
  }
}
for (const button of document.querySelectorAll("nav button")) button.onclick = () => {
  if (mode === button.dataset.tab || checking) return;
  version++;
  clearTimeout(timer);
  mode = button.dataset.tab;
  $("secret").value = $("code").value = "";
  notice("");
  for (const tab of document.querySelectorAll("nav button")) {
    tab.setAttribute("aria-pressed", String(tab === button));
    $(tab.dataset.tab).hidden = tab !== button;
  }
  if (mode === "qr") refresh();
};
$("renew").onclick = refresh;
$("send").onclick = () => submit("send");
for (const id of ["sms","password"]) $(id).onsubmit = e => { e.preventDefault(); submit(id); };
setInterval(tick, 1000);
refresh();
