import type { MetadataRoute } from "next";

// Makes RidePool installable to the home screen (Android, desktop Chrome/Edge, iOS 16.4+).
export default function manifest(): MetadataRoute.Manifest {
  return {
    name: "RidePool",
    short_name: "RidePool",
    description: "Share cabs with verified people from your campus and split the fare.",
    start_url: "/trips",
    scope: "/",
    display: "standalone",
    orientation: "portrait",
    background_color: "#f8fafc",
    theme_color: "#0f766e",
    icons: [
      { src: "/icons/icon-192.png", sizes: "192x192", type: "image/png" },
      { src: "/icons/icon-512.png", sizes: "512x512", type: "image/png" },
      { src: "/icons/icon-maskable-512.png", sizes: "512x512", type: "image/png", purpose: "maskable" },
    ],
  };
}
