# syntax=docker/dockerfile:1
# RidePool web app: Next.js standalone server.
#
# The build stage runs on the CI machine's own architecture ($BUILDPLATFORM) even when the image is
# for arm64: the output is plain JavaScript, so there is no slow emulated `npm ci` / `next build`.
# Only the small runtime stage is per-architecture.

FROM --platform=$BUILDPLATFORM node:24-alpine AS build
WORKDIR /app
ENV NEXT_TELEMETRY_DISABLED=1
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
# Baked into the build (next.config is read at build time). The proxy normally handles /api itself.
ARG BACKEND_URL=http://backend:8080
ENV BACKEND_URL=$BACKEND_URL
RUN npm run build \
 # sharp is traced for the build machine's CPU; the image optimizer is off, so drop it (see next.config.ts)
 && rm -rf .next/standalone/node_modules/@img .next/standalone/node_modules/sharp \
 && if find .next/standalone -name '*.node' | grep -q .; then echo "native module in standalone output" >&2; exit 1; fi

FROM node:24-alpine AS runtime
WORKDIR /app
ENV NODE_ENV=production \
    NEXT_TELEMETRY_DISABLED=1 \
    PORT=3000 \
    HOSTNAME=0.0.0.0
# server.js + traced node_modules, then the static assets it does not copy by itself
COPY --from=build --chown=node:node /app/.next/standalone ./
COPY --from=build --chown=node:node /app/.next/static ./.next/static
COPY --from=build --chown=node:node /app/public ./public
USER node
EXPOSE 3000
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1:3000/login >/dev/null || exit 1
CMD ["node", "server.js"]
