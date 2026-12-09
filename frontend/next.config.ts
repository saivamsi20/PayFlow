import type { NextConfig } from "next";

const PAYFLOW_API_URL = process.env.PAYFLOW_API_URL || "http://127.0.0.1:8080";

const nextConfig: NextConfig = {
  output: "standalone",
  typescript: {
    // FRONTEND_PLAN §11.1: build fails on type errors (strict contract enforcement)
    ignoreBuildErrors: false,
  },
  reactStrictMode: true,
  async rewrites() {
    return [
      // Dev proxy (FRONTEND_PLAN §6.1): relative browser paths hit the Spring Boot API
      { source: "/api/v1/:path*", destination: `${PAYFLOW_API_URL}/v1/:path*` },
      { source: "/api/actuator/:path*", destination: `${PAYFLOW_API_URL}/actuator/:path*` },
    ];
  },
};

export default nextConfig;
