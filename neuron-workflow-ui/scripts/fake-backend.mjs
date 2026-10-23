import { createHash, randomBytes } from "node:crypto";
import { createServer } from "node:http";

const host = process.env.AIOS_FAKE_BACKEND_HOST || "127.0.0.1";
const port = Number(process.env.AIOS_FAKE_BACKEND_PORT || "18080");
const allowedOrigin = process.env.AIOS_FAKE_BACKEND_ORIGIN || "http://localhost:5173";
const sessionCookie = "aios_fake_session";

function json(res, status, body, extraHeaders = {}) {
  const payload = JSON.stringify(body);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(payload),
    ...extraHeaders,
  });
  res.end(payload);
}

function applyCors(req, res) {
  const origin = req.headers.origin;
  if (origin === allowedOrigin) {
    res.setHeader("access-control-allow-origin", origin);
    res.setHeader("access-control-allow-credentials", "true");
    res.setHeader("vary", "Origin");
  }
  res.setHeader("access-control-allow-headers", "content-type, authorization, x-trace-id");
  res.setHeader("access-control-allow-methods", "GET, POST, DELETE, OPTIONS");
}

function hasSession(req) {
  return String(req.headers.cookie || "").split(";").some((entry) => entry.trim().startsWith(`${sessionCookie}=`));
}

function requireSession(req, res) {
  if (hasSession(req)) return true;
  json(res, 401, { code: "SESSION_INVALID", message: "会话失效", traceId: "fake-auth" });
  return false;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on("data", (chunk) => chunks.push(chunk));
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

function websocketFrame(text, opcode = 0x1) {
  const payload = Buffer.from(text);
  if (payload.length < 126) return Buffer.concat([Buffer.from([0x80 | opcode, payload.length]), payload]);
  if (payload.length < 65_536) {
    const header = Buffer.alloc(4);
    header[0] = 0x80 | opcode;
    header[1] = 126;
    header.writeUInt16BE(payload.length, 2);
    return Buffer.concat([header, payload]);
  }
  const header = Buffer.alloc(10);
  header[0] = 0x80 | opcode;
  header[1] = 127;
  header.writeBigUInt64BE(BigInt(payload.length), 2);
  return Buffer.concat([header, payload]);
}

function sendFakeEvent(socket, path) {
  const permission = path.includes("permission");
  const event = {
    schemaVersion: 1,
    eventId: `fake-${permission ? "permission" : "alerts"}-1`,
    type: permission ? "permission.fake.ready" : "sys.fake.ready",
    sequence: 1,
    timestamp: Date.now(),
    traceId: "fake-trace",
    payload: permission
      ? { requestId: "fake-request", description: "fake backend" }
      : { message: "fake backend ready" },
    cursor: "fake-cursor-1",
    organizationId: "fake-org",
    executorId: "fake-executor",
    runId: "fake-run",
  };
  socket.write(websocketFrame(JSON.stringify(event)));
}

function handleClientFrames(socket, path) {
  let pending = Buffer.alloc(0);
  socket.on("data", (chunk) => {
    pending = Buffer.concat([pending, chunk]);
    while (pending.length >= 2) {
      const first = pending[0];
      const second = pending[1];
      const opcode = first & 0x0f;
      const masked = (second & 0x80) !== 0;
      let length = second & 0x7f;
      let offset = 2;
      if (length === 126) {
        if (pending.length < 4) return;
        length = pending.readUInt16BE(2);
        offset = 4;
      } else if (length === 127) {
        if (pending.length < 10) return;
        const longLength = pending.readBigUInt64BE(2);
        if (longLength > BigInt(Number.MAX_SAFE_INTEGER)) return;
        length = Number(longLength);
        offset = 10;
      }
      const maskOffset = masked ? 4 : 0;
      if (pending.length < offset + maskOffset + length) return;
      const mask = masked ? pending.subarray(offset, offset + 4) : null;
      const payloadStart = offset + maskOffset;
      const payload = Buffer.from(pending.subarray(payloadStart, payloadStart + length));
      pending = pending.subarray(payloadStart + length);
      if (mask) {
        for (let index = 0; index < payload.length; index += 1) payload[index] ^= mask[index % 4];
      }
      if (opcode === 0x8) {
        socket.end();
        return;
      }
      if (opcode === 0x9) {
        socket.write(websocketFrame(payload.toString("utf8"), 0xA));
        continue;
      }
      if (opcode !== 0x1) continue;
      try {
        const message = JSON.parse(payload.toString("utf8"));
        if (message.type === "PING") socket.write(websocketFrame(JSON.stringify({ type: "PONG" })));
      } catch {
        // Browser preparation server ignores non-JSON application frames.
      }
    }
  });
  setTimeout(() => {
    if (!socket.destroyed) sendFakeEvent(socket, path);
  }, 25);
}

function upgradeWebSocket(req, socket) {
  const requestUrl = new URL(req.url || "/", `http://${req.headers.host || `${host}:${port}`}`);
  if (requestUrl.searchParams.has("token")) {
    socket.end("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n");
    return;
  }
  const key = req.headers["sec-websocket-key"];
  if (typeof key !== "string") {
    socket.end("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n");
    return;
  }
  const accept = createHash("sha1").update(`${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11`).digest("base64");
  socket.write([
    "HTTP/1.1 101 Switching Protocols",
    "Upgrade: websocket",
    "Connection: Upgrade",
    `Sec-WebSocket-Accept: ${accept}`,
    "\r\n",
  ].join("\r\n"));
  handleClientFrames(socket, requestUrl.pathname);
}

function checkOnly() {
  if (!Number.isInteger(port) || port < 1024 || port > 65_535) {
    throw new Error(`AIOS_FAKE_BACKEND_PORT must be between 1024 and 65535: ${port}`);
  }
  console.log(`[fake-backend] config host=${host} port=${port} origin=${allowedOrigin}`);
}

if (process.argv.includes("--check")) {
  checkOnly();
} else {
  checkOnly();
  const server = createServer(async (req, res) => {
    applyCors(req, res);
    if (req.method === "OPTIONS") {
      res.writeHead(204);
      res.end();
      return;
    }
    const requestUrl = new URL(req.url || "/", `http://${req.headers.host || `${host}:${port}`}`);
    if (requestUrl.pathname === "/health") {
      json(res, 200, { status: "ok", backend: "fake", port });
      return;
    }
    if (req.method === "POST" && requestUrl.pathname === "/api/auth/session") {
      const value = randomBytes(12).toString("hex");
      json(res, 201, { code: "SESSION_CREATED", expiresAt: Date.now() + 300_000 }, {
        "set-cookie": `${sessionCookie}=${value}; HttpOnly; SameSite=Lax; Path=/; Max-Age=300`,
      });
      return;
    }
    if (!requireSession(req, res)) return;
    if (req.method === "GET" && requestUrl.pathname === "/api/wiki") {
      json(res, 200, { entries: [{ id: "fake-entry", title: "Fake backend", content: "offline" }] });
      return;
    }
    if (requestUrl.pathname === "/api/permission/mode") {
      if (req.method === "GET") {
        json(res, 200, { bypass: false });
        return;
      }
      if (req.method === "POST") {
        await readBody(req);
        json(res, 200, { bypass: true });
        return;
      }
      if (req.method === "DELETE") {
        json(res, 200, { bypass: false });
        return;
      }
    }
    json(res, 404, { code: "NOT_FOUND", message: "fake route not found", traceId: "fake-404" });
  });
  server.on("upgrade", (req, socket) => upgradeWebSocket(req, socket));
  server.listen(port, host, () => console.log(`[fake-backend] listening on http://${host}:${port}`));
}
