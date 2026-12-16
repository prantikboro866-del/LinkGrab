FROM node:20-bookworm-slim

ENV DEBIAN_FRONTEND=noninteractive \
    DENO_INSTALL=/usr/local \
    PORT=10000 \
    PATH="/opt/ytdlp-venv/bin:/usr/local/bin:${PATH}"

RUN apt-get update && \
    apt-get install -y --no-install-recommends \
      python3 \
      python3-venv \
      python3-pip \
      ffmpeg \
      curl \
      unzip \
      ca-certificates && \
    python3 -m venv /opt/ytdlp-venv && \
    /opt/ytdlp-venv/bin/pip install --no-cache-dir --upgrade pip && \
    /opt/ytdlp-venv/bin/pip install --no-cache-dir --upgrade "yt-dlp[default]" && \
    ln -sf /opt/ytdlp-venv/bin/yt-dlp /usr/local/bin/yt-dlp && \
    curl -fsSL https://deno.land/install.sh | sh -s -- -y && \
    chmod a+rx /usr/local/bin/deno /usr/local/bin/yt-dlp && \
    yt-dlp --version && \
    deno --version && \
    ffmpeg -version | head -n 1 && \
    apt-get clean && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY cloud-run-ytdlp/package.json cloud-run-ytdlp/server.js ./

EXPOSE 10000
STOPSIGNAL SIGTERM
CMD ["node", "server.js"]
