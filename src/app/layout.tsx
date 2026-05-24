import type { Metadata, Viewport } from "next";
import { Inter } from "next/font/google";
import { SpeedInsights } from "@vercel/speed-insights/next";
import "./globals.css";

const inter = Inter({
  subsets: ["latin"],
  variable: "--font-inter",
  display: "swap",
});

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
  themeColor: "#09090b",
};

export const metadata: Metadata = {
  title: "HubHop - Real-Time Sydney Transit Planner",
  description:
    "Plan your Sydney public transport journeys in real time with HubHop. Integrated with Transport for NSW Trip Planner API for live train, bus, and ferry data.",
  keywords: [
    "Sydney transit",
    "TfNSW",
    "train tracker",
    "public transport planner",
    "HubHop",
  ],
  authors: [{ name: "HubHop" }],
};

export default function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  return (
    <html lang="en" className={inter.variable}>
      <body className="font-sans antialiased bg-zinc-950 text-zinc-100 min-h-screen">
        {children}
        <SpeedInsights />
      </body>
    </html>
  );
}
