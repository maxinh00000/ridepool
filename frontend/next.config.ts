import type { NextConfig } from "next";

// The browser talks only to this origin: /api/* is proxied to the Spring backend, so there is
// no CORS to configure and the backend URL never appears in client code. In production the
// reverse proxy (deploy/Caddyfile) sends /api and /ws straight to Spring; this rewrite is the
// fallback. next.config is read at build time, so BACKEND_URL must be set when building.
const backend = process.env.BACKEND_URL ?? "http://localhost:8080";

const nextConfig: NextConfig = {
  output: "standalone", // .next/standalone: server.js + only the node_modules it needs (Dockerfile)
  // No next/image in the app (icons are static files). Turning the optimizer off keeps the server
  // free of native modules (sharp), so the image built on x64 CI also runs on arm64 servers.
  images: { unoptimized: true },
  cacheComponents: true,
  partialPrefetching: true,
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
  async rewrites() {
    return [{ source: "/api/:path*", destination: `${backend}/api/:path*` }];
  },
};

export default nextConfig;
