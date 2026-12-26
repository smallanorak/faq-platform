// FAQ Platform · Anna App 前端：把问题交给本地 Executa，由它用租户凭据调开放接口。
import { AnnaAppRuntime } from "/static/anna-apps/_sdk/latest/index.js";

const EXECUTA_HANDLE = "faq-assistant";
const DEV_FALLBACK_TOOL_ID = "tool-dev-faq-platform-assistant";
const TOOL_ID = window.__ANNA_TOOL_IDS__?.[EXECUTA_HANDLE] || DEV_FALLBACK_TOOL_ID;

const SOURCE_LABEL = {
  FAQ: "命中标准问答",
  GENERATED: "模型生成",
  CHITCHAT: "闲聊",
  FALLBACK: "兜底",
  REJECTED: "安全拦截",
};

const el = {
  thread: document.getElementById("thread"),
  intro: document.getElementById("intro"),
  form: document.getElementById("composer"),
  input: document.getElementById("question"),
  send: document.getElementById("send"),
  badge: document.getElementById("status-badge"),
  template: document.getElementById("turn-template"),
};

let anna = null;
let busy = false;

function setBadge(text, tone) {
  el.badge.textContent = text;
  el.badge.className = "badge" + (tone ? " " + tone : "");
}

function autoGrow() {
  el.input.style.height = "auto";
  el.input.style.height = Math.min(el.input.scrollHeight, 140) + "px";
}

function renderTurn(question, payload, isError) {
  const node = el.template.content.firstElementChild.cloneNode(true);
  node.querySelector(".q").textContent = question;

  const box = node.querySelector(".a");
  if (isError) {
    box.classList.add("error");
    const sourceEl = node.querySelector(".source");
    sourceEl.textContent = "调用失败";
    sourceEl.className = "source rejected";
    node.querySelector(".answer").textContent = payload;
    return node;
  }

  const source = payload.source || "";
  const sourceEl = node.querySelector(".source");
  sourceEl.textContent = SOURCE_LABEL[source] || source || "未知来源";
  sourceEl.className = "source " + (source ? source.toLowerCase() : "");

  const meta = [];
  if (typeof payload.cost_ms === "number") meta.push(payload.cost_ms + " ms");
  if (payload.hits && payload.hits.length) meta.push("召回 " + payload.hits.length + " 条");
  node.querySelector(".meta").textContent = meta.join(" · ");

  node.querySelector(".answer").textContent = payload.answer || "（空答案）";

  if (payload.suggestion) {
    const sug = node.querySelector(".suggestion");
    sug.hidden = false;
    sug.textContent = "你是不是想问：" + payload.suggestion;
  }

  if (payload.hits && payload.hits.length) {
    node.querySelector(".hits").hidden = false;
    const list = node.querySelector(".hit-list");
    payload.hits.forEach((hit) => {
      const li = document.createElement("li");
      const q = document.createElement("span");
      q.textContent = hit.question || "";
      const score = document.createElement("b");
      score.textContent = " · " + hit.score + (hit.matchedBy ? " · " + hit.matchedBy : "");
      li.append(q, score);
      list.append(li);
    });
  }

  if (payload.trace_id) {
    const trace = node.querySelector(".trace");
    trace.hidden = false;
    trace.textContent = "traceId " + payload.trace_id;
  }

  return node;
}

async function ask(question) {
  if (busy) return;
  busy = true;
  el.send.disabled = true;
  if (el.intro) el.intro.remove();

  const pending = document.createElement("article");
  pending.className = "turn";
  pending.innerHTML =
    '<p class="q"></p><div class="a"><div class="a-head"><span class="source">…</span></div><p class="answer">正在问你的知识库…</p></div>';
  pending.querySelector(".q").textContent = question;
  el.thread.append(pending);
  el.thread.scrollTop = el.thread.scrollHeight;

  try {
    if (!anna) {
      pending.replaceWith(renderTurn(question, "还没连上 Anna 宿主。请在 Anna 的 App 窗口里打开本页面。", true));
      return;
    }
    const out = await anna.tools.invoke({ tool_id: TOOL_ID, method: "ask", args: { question } });
    if (out && out.success === false) {
      pending.replaceWith(renderTurn(question, out.error || "Executa 返回失败", true));
    } else {
      pending.replaceWith(renderTurn(question, out || {}, false));
    }
  } catch (error) {
    pending.replaceWith(renderTurn(question, error.message || String(error), true));
  } finally {
    busy = false;
    el.send.disabled = false;
    el.thread.scrollTop = el.thread.scrollHeight;
  }
}

async function main() {
  el.form.addEventListener("submit", (event) => {
    event.preventDefault();
    const question = el.input.value.trim();
    if (!question) return;
    el.input.value = "";
    autoGrow();
    ask(question);
  });

  el.input.addEventListener("input", autoGrow);
  el.input.addEventListener("keydown", (event) => {
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault();
      el.form.requestSubmit();
    }
  });

  document.querySelectorAll(".chip").forEach((chip) => {
    chip.addEventListener("click", () => {
      el.input.value = chip.textContent;
      el.form.requestSubmit();
    });
  });

  try {
    anna = await AnnaAppRuntime.connect();
    await anna.window.set_title({ title: "FAQ Platform" });
    setBadge("已连接", "ok");
    el.input.focus();
  } catch {
    setBadge("宿主未连接", "warn");
  }
}

main();
