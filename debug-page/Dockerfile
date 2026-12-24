ARG NODE_IMAGE=node:22-alpine
ARG NPM_REGISTRY=https://registry.npmmirror.com

FROM ${NODE_IMAGE} AS web
ARG NPM_REGISTRY
WORKDIR /web
COPY package.json package-lock.json* ./
RUN npm config set registry "$NPM_REGISTRY" && npm ci --no-audit --no-fund
COPY index.html vite.config.js ./
COPY src ./src
RUN npm run build

FROM ${NODE_IMAGE}
WORKDIR /app
COPY server.mjs ./
COPY --from=web /web/dist ./dist
ENV PORT=8787 \
    HOST=0.0.0.0 \
    DEBUG_LOG_DIR=/app/data \
    PUBLIC_BASE_URL=https://debug.cosvast.com
RUN mkdir -p /app/data
VOLUME /app/data
EXPOSE 8787
CMD ["node", "server.mjs"]
