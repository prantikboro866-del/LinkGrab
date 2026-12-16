FROM node:20-slim

RUN apt-get update && \
    apt-get install -y --no-install-recommends python3 ffmpeg curl ca-certificates && \
    curl -L https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp -o /usr/local/bin/yt-dlp && \
    chmod a+rx /usr/local/bin/yt-dlp && \
    apt-get clean && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY cloud-run-ytdlp/package.json ./
RUN npm install --omit=dev
COPY cloud-run-ytdlp/server.js ./

ENV PORT=8080
EXPOSE 8080
CMD ["node", "server.js"]
