const http = require("node:http");

const port = Number(process.env.PORT || 3000);

if (!Number.isInteger(port) || port < 1 || port > 65535) {
  throw new RangeError("PORT must be an integer between 1 and 65535");
}

const server = http.createServer((request, response) => {
  const pathname = new URL(request.url || "/", "http://localhost").pathname;

  if (request.method === "GET" && pathname === "/") {
    response.writeHead(200, { "Content-Type": "application/json; charset=utf-8" });
    response.end(JSON.stringify({
      status: "success",
      message: "LinkGrab API is running!",
    }));
    return;
  }

  response.writeHead(404, { "Content-Type": "application/json; charset=utf-8" });
  response.end(JSON.stringify({ status: "error", message: "Not found" }));
});

server.listen(port, "0.0.0.0", () => {
  console.log(`LinkGrab API listening on port ${port}`);
});

let shuttingDown = false;

function shutdown(signal) {
  if (shuttingDown) {
    return;
  }

  shuttingDown = true;
  console.log(`${signal} received; closing HTTP server`);

  const shutdownTimeout = setTimeout(() => {
    console.error("HTTP server did not close before the shutdown timeout");
    process.exit(1);
  }, 10000);
  shutdownTimeout.unref();

  server.close((error) => {
    clearTimeout(shutdownTimeout);
    if (error) {
      console.error("Failed to close HTTP server:", error);
      process.exitCode = 1;
    }
  });
}

process.on("SIGTERM", () => shutdown("SIGTERM"));
process.on("SIGINT", () => shutdown("SIGINT"));
