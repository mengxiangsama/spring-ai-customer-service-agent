"use strict";

const byId = id => document.getElementById(id);
const desk = document.body.classList.contains("desk");
const input = byId("question");
const viewport = byId("viewport");
const states = { BOT: "智能客服", WAITING: "等待接入", HUMAN: "人工服务中", CLOSED: "会话已结束" };
const roles = { customer: "顾客", assistant: "知页助手", human: "人工坐席" };
let session, selected, photo, retry, mode;
let busy = false;
let polling = false;
let revision = 0;
let operation = 0;
let interruptible = false;
let documents = [];

function element(tag, text, className) {
  const node = document.createElement(tag);
  if (text != null) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function button(label, action) {
  const node = element("button", label, "secondary");
  node.type = "button";
  node.addEventListener("click", action);
  return node;
}

function values(container, rows) {
  const dl = element("dl");
  for (const [key, value] of rows) {
    if (value != null && value !== "") dl.append(element("dt", key), element("dd", value));
  }
  container.replaceChildren(dl);
}

function statusMessage(message = "", state = "") {
  byId("status").className = state;
  byId("status").textContent = message;
}

function showMode(value) {
  if (desk) return;
  mode = value;
  byId("mode").textContent = mode === "demo" ? "离线演示" : "AI 模型";
  byId("mode").classList.add("ready");
  byId("method").textContent = mode === "demo"
    ? "本地规则改写与向量检索。演示模式不识别图片，请补充文字。"
    : "问题、相关资料与咨询图片将发送至配置的模型服务，请先去除个人信息。";
}

function renderSources({ rewrittenQuery, sources = [] }) {
  const details = element("details");
  details.append(element("summary", "检索详情 · " + sources.length + " 条来源"));
  if (rewrittenQuery) details.append(element("p", "改写后的检索词　" + rewrittenQuery));
  for (const item of sources) {
    const score = Number.isFinite(item.score) ? " · 相似度 " + item.score.toFixed(3) : "";
    details.append(element("strong", item.title), element("small", item.source + score),
      element("blockquote", item.excerpt));
  }
  return details;
}

function renderProducts(products) {
  const list = element("div", null, "products");
  for (const product of products) {
    const card = element("section", null, "product");
    const price = /^[0-9.]+$/.test(product.price) ? "¥" + product.price : product.price;
    card.append(element("strong", product.name), element("p", product.description), element("b", price));
    if (!desk) card.append(button("选中并追问", () => {
      selected = product;
      updateControls();
      input.focus();
    }));
    list.append(card);
  }
  return list;
}

function renderMessage({ role, text, hasImage, detail }) {
  if (role === "system") return element("p", text, "notice");
  const mine = desk ? role === "human" : role === "customer";
  const item = element("article", null, mine ? "message mine" : "message");
  const bubble = element("div", null, "bubble");
  if (hasImage) bubble.append(element("small", "附有图片 · 历史不展示原图"));
  bubble.append(element("p", text));
  item.append(element("small", mine ? "我" : roles[role]), bubble);
  if (detail?.products?.length) item.append(renderProducts(detail.products));
  if (detail?.rewrittenQuery || detail?.sources?.length) item.append(renderSources(detail));
  return item;
}

function renderContext() {
  const { messages, ticketId, state } = session;
  const lastSearch = messages.findLast(message => message.detail?.rewrittenQuery);
  const lastAnswer = messages.findLast(message => message.detail)?.detail;
  const outcomes = { ANSWERED: "已回答", NEEDS_CLARIFICATION: "待补充", INSUFFICIENT_EVIDENCE: "依据不足" };
  values(byId("context"), [
    ["服务状态", states[state]],
    ["历史消息", messages.length + " 条"],
    ["工单号", ticketId],
    ["选中商品", selected?.name],
    ["助手回复", outcomes[lastAnswer?.status]],
    ["最近检索", lastSearch?.detail.rewrittenQuery]
  ]);
}

function renderSession(next, scroll) {
  if (JSON.stringify(next) === JSON.stringify(session)) return;
  const reset = session && (session.ticketId && session.ticketId !== next.ticketId ||
    session.messages.length && !next.messages.length);
  if (reset) clearDraft();
  const log = byId("messages");
  const nearBottom = viewport.scrollHeight - viewport.clientHeight - viewport.scrollTop < 70;
  // Keep previously expanded citations open when another message arrives.
  let keep = 0;
  while (keep < next.messages.length && session?.messages[keep] &&
    JSON.stringify(session.messages[keep]) === JSON.stringify(next.messages[keep])) keep++;
  while (log.childElementCount > keep) log.lastElementChild.remove();
  for (const message of next.messages.slice(keep)) log.append(renderMessage(message));
  session = next;
  byId("channel").textContent = desk && next.state === "BOT" ? "等待转人工" : states[next.state];
  byId("welcome").hidden = next.messages.length > 0;
  if (!desk && next.state !== "BOT") {
    selected = null;
    removePhoto();
  }
  updateControls();
  if (!next.messages.length) viewport.scrollTop = 0;
  else if (scroll || nearBottom || !keep) viewport.scrollTop = viewport.scrollHeight;
}

function filterRules() {
  const query = byId("search").value.trim().toLowerCase();
  const list = byId("documents");
  list.replaceChildren();
  for (const rule of documents) {
    if (!(rule.title + rule.excerpt).toLowerCase().includes(query)) continue;
    const details = element("details");
    const insert = button("插入回复", () => {
      if (input.value.length - (input.selectionEnd - input.selectionStart) + rule.excerpt.length > input.maxLength) {
        statusMessage("加入条款后将超出回复字数，请先精简草稿。", "error");
        return;
      }
      input.setRangeText(rule.excerpt, input.selectionStart, input.selectionEnd, "end");
      updateControls();
      input.focus();
    });
    insert.disabled = busy || session?.state !== "HUMAN";
    details.append(element("summary", rule.title), element("p", rule.excerpt), insert);
    list.append(details);
  }
  if (!list.childElementCount) list.append(element("p", "未找到匹配的店铺规则。"));
}

let faqs = [];
let faqBusy = false;
let lastFaqWrite = -1;

function faqNotice(text, failed = false) {
  const status = byId("faq-status");
  status.className = failed ? "error" : "";
  status.textContent = text;
}

function updateFaqControls() {
  byId("faq-save").disabled = faqBusy || faqs.length >= 20;
  document.querySelectorAll("#faq-list button").forEach(node => { node.disabled = faqBusy; });
}

function renderFaqs(entries) {
  faqs = entries;
  byId("faq-count").textContent = entries.length + " / 20";
  const list = byId("faq-list");
  list.replaceChildren();
  if (entries.length >= 20) list.append(element("p", "已达 20 条上限，请先移除不需要的问答。"));
  if (!entries.length) list.append(element("p", "暂无问答。保存草稿后，展开问题即可审核发布。"));
  for (const { id, question, answer, published } of entries) {
    const item = element("details");
    const summary = element("summary", (published ? "已发布 · " : "草稿 · ") + question);
    const actions = element("div", null, "actions");
    if (!published) actions.append(button("审核发布", () => changeFaq({ action: "PUBLISH", id })));
    actions.append(button("移除", () => {
      if (confirm("确定移除这条问答？\n" + question)) changeFaq({ action: "REMOVE", id });
    }));
    item.append(summary, element("p", answer), actions);
    list.append(item);
  }
  updateFaqControls();
}

async function changeFaq(body) {
  if (faqBusy) return;
  faqBusy = true;
  updateFaqControls();
  const draft = body.action === "DRAFT";
  const question = byId("faq-question");
  const answer = byId("faq-answer");
  question.readOnly = answer.readOnly = draft;
  faqNotice("正在更新问答…");
  try {
    const entries = await request("desk/faq", body);
    // Ignore any poll started before this write completed.
    lastFaqWrite = revision;
    renderFaqs(entries);
    if (draft) question.value = answer.value = "";
    faqNotice({ DRAFT: "已保存草稿，展开问题即可审核发布。", PUBLISH: "问答已发布。", REMOVE: "问答已移除。" }[body.action]);
  } catch (error) {
    faqNotice(error.hint || "更新未确认，请核对列表后再试。", true);
    byId("faq-status").scrollIntoView({ block: "nearest" });
  } finally {
    question.readOnly = answer.readOnly = false;
    faqBusy = false;
    updateFaqControls();
  }
}

function renderDesk({ documents: rules, stats, faqs: entries = [] }) {
  if (!faqBusy && revision > lastFaqWrite &&
      (!byId("faq-count").textContent || JSON.stringify(entries) !== JSON.stringify(faqs))) {
    renderFaqs(entries);
  }
  if (JSON.stringify(rules) !== JSON.stringify(documents)) {
    documents = rules;
    filterRules();
  }
  values(byId("stats"), [
    ["提问", stats.questions], ["已回答", stats.answered],
    ["依据不足", stats.insufficient], ["转人工", stats.handoffs],
    ["接入比例", stats.handoffs ? stats.accepted + " / " + stats.handoffs : "暂无工单"],
    ["平均耗时", Math.round(stats.avgMillis) + " ms"]
  ]);
}

function updateControls() {
  const state = session?.state;
  const enabled = !busy && (desk ? state === "HUMAN" : state && state !== "CLOSED");
  const bot = state === "BOT";
  input.disabled = !enabled;
  input.required = !photo;
  byId("send").disabled = !enabled || (!input.value.trim() && !photo);
  byId("length").textContent = input.value.length + " / " + input.maxLength;
  if (desk) {
    byId("accept").hidden = state !== "WAITING";
    byId("resolve").hidden = state !== "HUMAN";
    byId("accept").disabled = byId("resolve").disabled = busy;
    input.placeholder = state === "HUMAN" ? "请输入回复，或从店铺规则中插入条款" : "接入顾客后即可回复";
    document.querySelectorAll("#documents button").forEach(node => { node.disabled = !enabled; });
  } else {
    byId("reset").disabled = busy || !state;
    byId("handoff").hidden = !bot;
    byId("handoff").disabled = busy && !interruptible;
    byId("choose").disabled = !bot || busy || !mode;
    byId("remove").disabled = byId("clear-product").disabled = busy;
    byId("attached").hidden = !photo;
    byId("selected").hidden = !selected;
    byId("selection").textContent = selected ? "正在咨询 · " + selected.name : "";
    document.querySelectorAll(".shortcuts button, .product button").forEach(node => {
      node.disabled = !bot || busy;
    });
    input.placeholder = state === "CLOSED" ? "会话已结束，重置后可再次提问"
      : photo ? "可以补充图片中的问题"
      : selected ? "例如，42 码有现货吗？"
      : "请输入问题，请勿填写真实姓名、地址或联系方式";
  }
  if (session) renderContext();
}

async function request(path, body) {
  const options = { cache: "no-store", signal: AbortSignal.timeout(body ? 90000 : 12000) };
  if (body) {
    options.method = "POST";
    options.headers = { "Content-Type": "application/json" };
    options.body = JSON.stringify(body);
  }
  const response = await fetch("/api/" + path, options);
  if (!response.ok) {
    const error = new Error();
    if (response.status === 400 || response.status === 409) {
      const problem = await response.json().catch(() => ({}));
      if (path === "desk/faq") {
        error.hint = response.status === 400 ? "请检查字数，移除敏感信息和订单、库存等动态查询。"
          : "请核对列表中的重复问题、剩余容量和问答状态。";
      } else {
        error.hint = problem.message || "请检查输入和会话状态后重试。";
      }
    }
    throw error;
  }
  return response.json();
}

async function sync(scroll = false) {
  const current = ++revision;
  try {
    const data = await request(desk ? "desk" : "session");
    if (current !== revision) return;
    renderSession(desk ? data.session : data, scroll);
    if (desk) renderDesk(data);
    byId("connection").textContent = "";
  } catch {
    if (current === revision) byId("connection").textContent = "会话同步失败，正在尝试重新连接。";
  }
}

async function poll() {
  if (document.hidden || busy || polling) return;
  polling = true;
  try {
    await sync();
    if (!desk && !mode) {
      try {
        showMode((await request("info")).mode);
        updateControls();
      } catch {
        byId("mode").textContent = "模式未知";
      }
    }
  } finally {
    polling = false;
  }
}

async function submit(path, body, handoff = false) {
  // A handoff may supersede a slow model call. Ignore the obsolete result on this page.
  if (busy && !(handoff && interruptible)) return;
  const current = ++operation;
  busy = true;
  interruptible = path === "ask" && !handoff;
  revision++;
  updateControls();
  statusMessage(path === "ask" ? "正在发送消息…" : "正在更新会话…", "pending");
  try {
    const data = await request(path, body);
    if (current !== operation) return;
    clearDraft(path === "ask");
    if (path === "ask") {
      showMode(data.mode);
      // Only this turn can select a new card. Polling history must not undo a manual clear.
      selected = data.products?.length === 1 && data.sources?.length ? data.products[0] : undefined;
    } else renderSession(data, true);
    statusMessage();
  } catch (error) {
    if (current !== operation) return;
    const message = path === "ask" ? "发送未确认，可保持内容不变并重试。" : "操作未确认，请检查当前会话状态。";
    statusMessage(error.hint || message, "error");
  } finally {
    if (current === operation) {
      interruptible = false;
      updateControls();
      await sync(true);
      busy = false;
      updateControls();
    }
  }
}

function ask(question, handoff = false) {
  // An explicit clear differs from a reply that omits a product while filling in a missing detail.
  const payload = { question, productId: selected === null ? "" : selected?.id, image: photo };
  // Retries of the same draft use the same server-side idempotency key.
  if (!retry || retry.question !== question || retry.productId !== payload.productId || retry.image !== photo) {
    retry = { ...payload, messageId: crypto.randomUUID() };
  }
  submit("ask", retry, handoff);
}

function deskAction(action) {
  const body = { action, ticketId: session.ticketId };
  if (action === "REPLY") body.text = input.value.trim();
  submit("desk/action", body);
}

function removePhoto() {
  photo = null;
  byId("preview").removeAttribute("src");
  byId("filename").textContent = "";
  byId("file").value = "";
}

function clearDraft(keepProduct = false) {
  input.value = "";
  retry = null;
  if (!keepProduct) selected = null;
  if (!desk) removePhoto();
}

function attachPhoto(file) {
  if (!file) return;
  if (!["image/jpeg", "image/png"].includes(file.type) || !file.size || file.size > 2 * 1024 * 1024) {
    statusMessage("请选择不超过 2 MiB 的 JPEG 或 PNG 图片。", "error");
    byId("file").value = "";
    return;
  }
  const reader = new FileReader();
  reader.onload = () => {
    if (byId("file").files[0] !== file || session.state !== "BOT" || busy) return;
    photo = reader.result;
    byId("preview").src = photo;
    byId("filename").textContent = file.name;
    byId("photo-note").textContent = mode === "demo" ? "离线演示无法识图，请补充问题描述。"
      : "发送后图片将上传至模型服务，请先遮挡个人信息。";
    updateControls();
    statusMessage();
    input.focus();
  };
  reader.onerror = () => statusMessage("图片读取失败，请重新选择。", "error");
  reader.readAsDataURL(file);
}

byId("ask").addEventListener("submit", event => {
  event.preventDefault();
  if (byId("send").disabled) return;
  if (desk) deskAction("REPLY");
  else ask(input.value.trim());
});
input.addEventListener("input", () => {
  statusMessage();
  updateControls();
});
input.addEventListener("keydown", event => {
  if (event.key === "Enter" && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
    event.preventDefault();
    if (!event.repeat) byId("ask").requestSubmit();
  }
});

if (desk) {
  byId("faq-form").addEventListener("submit", event => {
    event.preventDefault();
    const question = byId("faq-question").value.trim();
    const answer = byId("faq-answer").value.trim();
    if (!question || !answer) return faqNotice("问题和标准答案都不能为空。", true);
    if (faqs.length >= 20) return faqNotice("已达 20 条上限，请先移除不需要的问答。", true);
    if (faqs.some(item => item.question === question)) return faqNotice("已有相同问题，请检查问答列表。", true);
    changeFaq({ action: "DRAFT", question, answer });
  });
  byId("search").addEventListener("input", filterRules);
  byId("accept").addEventListener("click", () => deskAction("ACCEPT"));
  byId("resolve").addEventListener("click", () => {
    if (confirm("结束本次人工服务？顾客需要重置会话才能再次提问。")) deskAction("CLOSE");
  });
} else {
  byId("reset").addEventListener("click", () => {
    if (confirm("重置后将清除当前会话记录和草稿，确定继续？")) submit("session/reset", {});
  });
  byId("handoff").addEventListener("click", () => {
    if (confirm("转到本地模拟坐席？请在同一浏览器打开坐席工作台接入。未发送的草稿会被清除。")) {
      selected = null;
      removePhoto();
      input.value = "转人工";
      ask(input.value, true);
    }
  });
  byId("clear-product").addEventListener("click", () => {
    selected = null;
    updateControls();
  });
  byId("choose").addEventListener("click", () => byId("file").click());
  byId("file").addEventListener("change", event => attachPhoto(event.target.files[0]));
  byId("remove").addEventListener("click", () => {
    removePhoto();
    updateControls();
  });
  document.querySelectorAll(".shortcuts button").forEach(node => node.addEventListener("click", () => {
    if ((photo || input.value) && !confirm("使用示例替换当前草稿并发送？")) return;
    selected = null;
    removePhoto();
    input.value = node.textContent.trim();
    updateControls();
    byId("ask").requestSubmit();
  }));
}

updateControls();
poll();
document.addEventListener("visibilitychange", poll);
setInterval(poll, 3000);
