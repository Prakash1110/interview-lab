import type { NextConfig } from "next";

const config: NextConfig = {
  devIndicators: false,
  experimental: { proxyTimeout: 120_000 },
  async rewrites() {
    const backend = process.env.INTERVIEW_BACKEND_URL ?? "http://127.0.0.1:8081";
    return [{ source: "/api/:path*", destination: `${backend}/api/:path*` }];
  },
};

export default config;
