"use strict";

const byId = id => document.getElementById(id);
const input = byId("question");
const form = byId("ask");
const examples = document.querySelectorAll(".examples button");
let pending;

function displayMode(mode) {
  const demo = mode === "demo";
  byId("mode").textContent = demo ? "离线演示" : "AI 模型";
  byId("mode").classList.add("ready");
  byId("method").textContent = demo
    ? "本地规则改写与向量检索"
    : "AI 改写与向量检索，问题和相关片段将发送至配置的模型服务";
}

async function loadInfo() {
  try {
    const response = await fetch("/api/info", { signal: AbortSignal.timeout(8000) });
    if (!response.ok) throw new Error();
    const info = await response.json();
    displayMode(info.mode);
    byId("count").textContent = info.documents + " 份示例文档";
  } catch {
    if (!byId("mode").classList.contains("ready")) byId("mode").textContent = "模式未知";
  }
}

function updateControls() {
  const busy = Boolean(pending);
  input.readOnly = busy;
  byId("length").textContent = input.value.length + " / " + input.maxLength;
  byId("submit").disabled = busy || !input.value.trim();
  byId("submit").hidden = busy;
  byId("cancel").hidden = !busy;
  examples.forEach(button => { button.disabled = busy; });
}

function statusMessage(message, state = "") {
  byId("status").className = state;
  byId("status").textContent = message;
}

function showAnswer({ mode, rewrittenQuery, answer, sources }) {
  displayMode(mode);
  byId("heading").textContent = sources.length ? "客服解答" : "未找到匹配的店铺规则";
  byId("answer").textContent = answer;
  byId("rewrite").textContent = rewrittenQuery || "沿用原问题";
  byId("ref-title").textContent = "查看检索详情 · " + sources.length + " 条来源";
  byId("references").open = false;
  byId("sources").replaceChildren();
  for (const item of sources) {
    const citation = byId("citation").content.cloneNode(true);
    citation.querySelector("h3").textContent = item.title;
    const score = Number.isFinite(item.score) ? " · 相似度 " + item.score.toFixed(3) : "";
    citation.querySelector("small").textContent = item.source + score;
    citation.querySelector("blockquote").textContent = item.excerpt;
    byId("sources").append(citation);
  }
  byId("result").hidden = false;
  byId("result").focus({ preventScroll: true });
  byId("result").scrollIntoView({ block: "nearest" });
}

form.addEventListener("submit", async event => {
  event.preventDefault();
  const question = input.value.trim();
  if (pending || !question) return;
  pending = new AbortController();
  updateControls();
  byId("result").hidden = true;
  statusMessage("正在查找相关店铺规则…", "loading");
  const timer = setTimeout(() => pending.abort("timeout"), 90000);
  try {
    const response = await fetch("/api/ask", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ question }),
      signal: pending.signal
    });
    if (!response.ok) {
      statusMessage(response.status === 400 ? "请检查问题内容后重新提交。" : "客服暂时无法回答，请稍后重试。", "error");
      return;
    }
    showAnswer(await response.json());
    statusMessage("");
  } catch {
    if (!pending.signal.aborted) statusMessage("无法获取回答，请检查网络后重试。", "error");
    else if (pending.signal.reason === "timeout") statusMessage("等待超时，请稍后重试。", "error");
    else statusMessage("已停止等待，你可以修改问题并重新提问。");
  } finally {
    clearTimeout(timer);
    pending = null;
    updateControls();
  }
});

byId("cancel").addEventListener("click", () => pending?.abort());
examples.forEach(button => button.addEventListener("click", () => {
  input.value = button.textContent.trim();
  updateControls();
  form.requestSubmit();
}));
input.addEventListener("input", () => {
  byId("result").hidden = true;
  statusMessage("");
  updateControls();
});
input.addEventListener("keydown", event => {
  if (event.key === "Enter" && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
    event.preventDefault();
    if (!event.repeat) form.requestSubmit();
  }
});

loadInfo();
updateControls();
