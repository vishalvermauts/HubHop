import { NextRequest, NextResponse } from "next/server";
import { getMockStopFinder } from "@/utils/mockData";
import type { AssignedStop, StopFinderLocation, StopFinderResponse } from "@/types/tfnsw";

const TFNSW_STOP_FINDER =
  "https://api.transport.nsw.gov.au/v1/tp/stop_finder";

const MAJOR_MODE_CLASSES = new Set([1, 2, 4, 7, 9]);
const NON_STOP_ID_PREFIX = /^(?:streetID|poiID|suburbID):/i;
const NON_STOP_TYPES = new Set(["street", "poi", "suburb", "locality", "address"]);

type LocationWithModes = StopFinderLocation & {
  modes?: number[];
  assignedStops?: Array<AssignedStop & { modes?: number[]; productClasses?: number[] }>;
};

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

function getLocationModes(loc: LocationWithModes): number[] {
  if (Array.isArray(loc.modes) && loc.modes.length > 0) return loc.modes;
  if (Array.isArray(loc.productClasses) && loc.productClasses.length > 0) return loc.productClasses;
  const firstAssigned = loc.assignedStops?.[0];
  if (Array.isArray(firstAssigned?.modes) && firstAssigned.modes.length > 0) return firstAssigned.modes;
  if (Array.isArray(firstAssigned?.productClasses) && firstAssigned.productClasses.length > 0) {
    return firstAssigned.productClasses;
  }
  return [];
}

function normalizeLocationModes(loc: LocationWithModes): LocationWithModes {
  const modes = getLocationModes(loc);
  if (modes.length === 0) return loc;
  return {
    ...loc,
    ...(Array.isArray(loc.modes) && loc.modes.length > 0 ? {} : { modes }),
    ...(Array.isArray(loc.productClasses) && loc.productClasses.length > 0 ? {} : { productClasses: modes }),
  };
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

function isMajorStation(loc: LocationWithModes, normalizedQuery: string): boolean {
  const modes = getLocationModes(loc);
  if (modes.some((m) => MAJOR_MODE_CLASSES.has(Number(m)))) return true;
  const label = (loc.disassembledName || loc.name || "").trim().toLowerCase();
  if (/\bstation\b/.test(label)) return true;
  if (normalizedQuery && (label === normalizedQuery || label === `${normalizedQuery} station`)) {
    return true;
  }
  return false;
}

function isSchoolOnlyStop(loc: LocationWithModes): boolean {
  const modes = getLocationModes(loc);
  return modes.length > 0 && modes.every((m) => Number(m) === 11);
}

function queryMatchScore(loc: LocationWithModes, normalizedQuery: string): number {
  if (!normalizedQuery) return 0;
  const fullLabel = (loc.disassembledName || loc.name || "").trim().toLowerCase();
  const baseLabel = fullLabel.split(",")[0]?.trim() || fullLabel;
  if (
    baseLabel === normalizedQuery ||
    baseLabel === `${normalizedQuery} station` ||
    baseLabel === `${normalizedQuery} wharf` ||
    baseLabel === `${normalizedQuery} light rail`
  ) {
    return 4;
  }
  if (baseLabel.startsWith(normalizedQuery)) return 3;
  const tokens = normalizedQuery.split(" ").filter((t) => t.length >= 2);
  if (baseLabel.includes(normalizedQuery)) return 2;
  if (tokens.length > 0 && tokens.every((t) => baseLabel.includes(t))) return 2;
  if (fullLabel.includes(normalizedQuery)) return 1;
  if (tokens.length > 0 && tokens.every((t) => fullLabel.includes(t))) return 1;
  return 0;
}

function filterAndRankStops(locations: LocationWithModes[], query: string): LocationWithModes[] {
  const normalizedQuery = query.trim().toLowerCase().replace(/\s+/g, " ");

  const valid = locations
    .filter((loc) => {
      if (!loc?.id) return false;
      if (NON_STOP_ID_PREFIX.test(loc.id)) return false;
      if (loc.type && NON_STOP_TYPES.has(loc.type.toLowerCase())) return false;
      if (isSchoolOnlyStop(loc)) return false;
      return true;
    })
    .map(normalizeLocationModes);

  valid.sort((a, b) => {
    const matchA = queryMatchScore(a, normalizedQuery);
    const matchB = queryMatchScore(b, normalizedQuery);
    if (matchA !== matchB) return matchB - matchA;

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
  const result: LocationWithModes[] = [];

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

  // Graceful mock fallback strictly when API key is missing in local dev
  if (isKeyMissing()) {
    const mock = getMockStopFinder(query);
    return NextResponse.json(mock, {
      headers: { "X-TrackAhead-Mode": "mock" },
    });
  }

  // Live TfNSW API (single 5500ms total budget across initial request + fallback retries)
  const budgetDeadline = Date.now() + 5500;
  const remainingMs = () => budgetDeadline - Date.now();
  try {
    const url = new URL(TFNSW_STOP_FINDER);
    url.searchParams.set("outputFormat", "rapidJSON");
    url.searchParams.set("coordOutputFormat", "EPSG:4326");
    url.searchParams.set("type_sf", "stop");
    url.searchParams.set("version", "10.2.1.42");
    url.searchParams.set("name_sf", query);

    const controller = new AbortController();
    const initialTimeoutMs = Math.min(4000, Math.max(100, remainingMs()));
    const timeoutId = setTimeout(() => controller.abort(), initialTimeoutMs);
    let res: Response;
    try {
      res = await fetch(url.toString(), {
        headers: {
          Authorization: `apikey ${process.env.TFNSW_API_KEY}`,
          Accept: "application/json",
        },
        next: { revalidate: 0 },
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timeoutId);
    }

    if (!res.ok) {
      return NextResponse.json(
        {
          error: {
            code: "stop_finder_unavailable",
            message: `Transport for NSW stop finder returned ${res.status}.`,
          },
        },
        { status: res.status === 401 ? 502 : 503, headers: { "Cache-Control": "no-store" } },
      );
    }

    const data = (await res.json()) as StopFinderResponse;
    let cleaned = filterAndRankStops((data.locations ?? []) as LocationWithModes[], query);

    // If type_sf=stop returned only fuzzy/suburb-only matches (e.g. regional stops for "Coogee Beach",
    // or "Dulwich Grove Light Rail, Dulwich Hill" for "Dulwich Hill Light Rail"), retry with the core
    // locality term (dropping generic words like "beach"/"light rail"/"station") so the actual hub wins.
    const normQ = query.trim().toLowerCase().replace(/\s+/g, " ");
    const hasExactOrTokenMatch = cleaned.some((loc) => queryMatchScore(loc, normQ) >= 2);
    if (!hasExactOrTokenMatch) {
      const coreQuery = normQ
        .replace(/\b(?:light\s+rail|tram|metro|beach|park|square|mall|plaza|centre|center|interchange|stn|station|wharf|stop)\b/gi, " ")
        .replace(/\s+/g, " ")
        .trim();
      const retryTerms = [coreQuery && coreQuery !== normQ ? coreQuery : null, query.trim()].filter(
        (t): t is string => Boolean(t),
      );
      for (const term of retryTerms) {
        const rem = remainingMs();
        if (rem < 800) break;
        const retryUrl = new URL(TFNSW_STOP_FINDER);
        retryUrl.searchParams.set("outputFormat", "rapidJSON");
        retryUrl.searchParams.set("coordOutputFormat", "EPSG:4326");
        retryUrl.searchParams.set("type_sf", term === coreQuery ? "stop" : "any");
        retryUrl.searchParams.set("version", "10.2.1.42");
        retryUrl.searchParams.set("name_sf", term);
        const retryCtrl = new AbortController();
        const retryTimer = setTimeout(() => retryCtrl.abort(), Math.min(rem, 4000));
        try {
          const retryRes = await fetch(retryUrl.toString(), {
            headers: {
              Authorization: `apikey ${process.env.TFNSW_API_KEY}`,
              Accept: "application/json",
            },
            next: { revalidate: 0 },
            signal: retryCtrl.signal,
          });
          if (retryRes.ok) {
            const retryData = (await retryRes.json()) as StopFinderResponse;
            const retryStops = filterAndRankStops((retryData.locations ?? []) as LocationWithModes[], term);
            const matched = retryStops.filter((loc) => queryMatchScore(loc, term.toLowerCase()) >= 1);
            if (matched.length > 0) {
              cleaned = matched.slice(0, 12);
              break;
            }
          }
        } catch {
          // Keep original results if fallback fails
        } finally {
          clearTimeout(retryTimer);
        }
      }
    }

    return NextResponse.json({
      ...data,
      locations: cleaned,
    } satisfies StopFinderResponse);
  } catch (err) {
    console.error("[stop-finder] API error:", err);
    return NextResponse.json(
      {
        error: {
          code: "stop_finder_unavailable",
          message: "Could not load stops from Transport for NSW.",
        },
      },
      { status: 503, headers: { "Cache-Control": "no-store" } },
    );
  }
}
