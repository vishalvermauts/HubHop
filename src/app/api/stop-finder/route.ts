import { NextRequest, NextResponse } from "next/server";
import { getMockStopFinder } from "@/utils/mockData";
import type { StopFinderResponse } from "@/types/tfnsw";

const TFNSW_STOP_FINDER =
  "https://api.transport.nsw.gov.au/v1/tp/stop_finder";

function isKeyMissing(): boolean {
  const key = process.env.TFNSW_API_KEY;
  return (
    !key ||
    key.trim() === "" ||
    key.startsWith("YOUR_") ||
    key === "PLACEHOLDER" ||
    key === "undefined"
  );
}

export async function GET(request: NextRequest) {
  const { searchParams } = new URL(request.url);
  const query = searchParams.get("query") ?? "";

  if (!query.trim()) {
    return NextResponse.json({ locations: [] } satisfies StopFinderResponse);
  }

  // ── Graceful Mock Fallback ─────────────────────────────────────────────────
  if (isKeyMissing()) {
    const mock = getMockStopFinder(query);
    return NextResponse.json(mock, {
      headers: { "X-TrackAhead-Mode": "mock" },
    });
  }

  // ── Live TfNSW API ─────────────────────────────────────────────────────────
  try {
    const url = new URL(TFNSW_STOP_FINDER);
    url.searchParams.set("outputFormat", "rapidJSON");
    url.searchParams.set("type_sf", "any");
    url.searchParams.set("version", "10.2.1.42");
    url.searchParams.set("name_sf", query);

    const res = await fetch(url.toString(), {
      headers: {
        Authorization: `apikey ${process.env.TFNSW_API_KEY}`,
        Accept: "application/json",
      },
      next: { revalidate: 0 },
    });

    if (!res.ok) {
      throw new Error(`TfNSW stop_finder returned ${res.status}`);
    }

    const data: StopFinderResponse = await res.json();
    return NextResponse.json(data);
  } catch (err) {
    console.error("[stop-finder] API error, falling back to mock:", err);
    const mock = getMockStopFinder(query);
    return NextResponse.json(mock, {
      headers: { "X-TrackAhead-Mode": "mock-fallback" },
    });
  }
}
