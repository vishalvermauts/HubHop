import { NextRequest, NextResponse } from "next/server";
import { getMockStopFinder } from "@/utils/mockData";
import type { StopFinderLocation, StopFinderResponse } from "@/types/tfnsw";

const TFNSW_STOP_FINDER =
  "https://api.transport.nsw.gov.au/v1/tp/stop_finder";

const MAJOR_MODE_CLASSES = new Set([1, 2, 4, 7, 9]);
const NON_STOP_ID_PREFIX = /^(?:streetID|poiID|suburbID):/i;
const NON_STOP_TYPES = new Set(["street", "poi", "suburb", "locality", "address"]);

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

function getLocationModes(loc: StopFinderLocation): number[] {
  const withModes = loc as StopFinderLocation & { modes?: number[] };
  if (Array.isArray(withModes.modes)) return withModes.modes;
  if (Array.isArray(loc.productClasses)) return loc.productClasses;
  return [];
}

function cleanedStationName(loc: StopFinderLocation): string {
  const raw = (loc.disassembledName || loc.name || "").trim();
  return raw
    .toLowerCase()
    .replace(/\s+/g, " ")
    .replace(/,\s*([^,]+)$/, (match, suffix) => {
      const base = raw.toLowerCase().replace(/,\s*[^,]+$/, "").trim();
      const s = String(suffix).trim();
      return base.startsWith(s) ? "" : match;
    })
    .trim();
}

function isMajorStation(loc: StopFinderLocation, normalizedQuery: string): boolean {
  const modes = getLocationModes(loc);
  if (modes.some((m) => MAJOR_MODE_CLASSES.has(Number(m)))) return true;
  const label = (loc.disassembledName || loc.name || "").trim().toLowerCase();
  if (/\bstation\b/.test(label)) return true;
  if (normalizedQuery && (label === normalizedQuery || label === `${normalizedQuery} station`)) {
    return true;
  }
  return false;
}

function filterAndRankStops(locations: StopFinderLocation[], query: string): StopFinderLocation[] {
  const normalizedQuery = query.trim().toLowerCase().replace(/\s+/g, " ");

  const valid = locations.filter((loc) => {
    if (!loc?.id) return false;
    if (NON_STOP_ID_PREFIX.test(loc.id)) return false;
    if (loc.type && NON_STOP_TYPES.has(loc.type.toLowerCase())) return false;
    return true;
  });

  valid.sort((a, b) => {
    const bestA = a.isBest === true ? 1 : 0;
    const bestB = b.isBest === true ? 1 : 0;
    if (bestA !== bestB) return bestB - bestA;

    const majorA = isMajorStation(a, normalizedQuery) ? 1 : 0;
    const majorB = isMajorStation(b, normalizedQuery) ? 1 : 0;
    if (majorA !== majorB) return majorB - majorA;

    const qualityA = typeof a.matchQuality === "number" ? a.matchQuality : 0;
    const qualityB = typeof b.matchQuality === "number" ? b.matchQuality : 0;
    if (qualityA !== qualityB) return qualityB - qualityA;

    return 0;
  });

  const seenIds = new Set<string>();
  const seenNames = new Set<string>();
  const result: StopFinderLocation[] = [];

  for (const loc of valid) {
    if (seenIds.has(loc.id)) continue;
    const nameKey = cleanedStationName(loc);
    if (nameKey && seenNames.has(nameKey)) continue;

    seenIds.add(loc.id);
    if (nameKey) seenNames.add(nameKey);
    result.push(loc);

    if (result.length >= 12) break;
  }

  return result;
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
    url.searchParams.set("type_sf", "stop");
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
    const cleaned = filterAndRankStops(data.locations ?? [], query);
    return NextResponse.json({
      ...data,
      locations: cleaned,
    } satisfies StopFinderResponse);
  } catch (err) {
    console.error("[stop-finder] API error, falling back to mock:", err);
    const mock = getMockStopFinder(query);
    return NextResponse.json(mock, {
      headers: { "X-TrackAhead-Mode": "mock-fallback" },
    });
  }
}
