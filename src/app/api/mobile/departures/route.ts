import {
  apiKey,
  applyExactTripUpdates,
  departuresAt,
  errorResponse,
  StopNotFoundError,
  type TransitMode,
} from "../shared";

export const dynamic = "force-dynamic";

const MODE_MAP: Record<string, TransitMode> = {
  train: "train",
  metro: "metro",
  lightrail: "lightRail",
  light_rail: "lightRail",
  bus: "bus",
  ferry: "ferry",
};

export async function GET(request: Request) {
  const url = new URL(request.url);
  const station = url.searchParams.get("station")?.trim();
  if (!station) return errorResponse("missing_station", "Provide a station name or stop ID.", 400);

  const rawMode = url.searchParams.get("mode")?.trim().toLowerCase();
  if (rawMode && !MODE_MAP[rawMode]) {
    return errorResponse("invalid_mode", "Mode must be train, metro, lightRail, ferry, or bus.", 400);
  }
  const onlyMode = rawMode ? MODE_MAP[rawMode] : undefined;

  let limit = 100;
  if (url.searchParams.has("limit")) {
    const rawLimit = url.searchParams.get("limit")?.trim() ?? "";
    const parsed = Number(rawLimit);
    if (!rawLimit || !Number.isFinite(parsed) || parsed < 1) {
      return errorResponse("invalid_limit", "Limit must be a positive integer.", 400);
    }
    limit = Math.max(1, Math.min(150, Math.trunc(parsed)));
  }

  if (!apiKey()) return errorResponse("missing_api_key", "Live Transport for NSW data is unavailable because the server API key is not configured.", 503);
  try {
    const result = await departuresAt(station, undefined, undefined, limit, onlyMode);
    let timeout: ReturnType<typeof setTimeout> | undefined;
    try {
      const journeys = await Promise.race([
        applyExactTripUpdates(result.journeys).catch(() => result.journeys),
        new Promise<typeof result.journeys>((resolve) => {
          timeout = setTimeout(resolve, 650, result.journeys);
        }),
      ]);
      return Response.json(
        { journeys },
        { headers: { "Cache-Control": "public, s-maxage=15, stale-while-revalidate=60" } },
      );
    } finally {
      clearTimeout(timeout);
    }
  } catch (error) {
    if (error instanceof StopNotFoundError) {
      return errorResponse("stop_not_found", error.message, 404);
    }
    const message = error instanceof Error ? error.message : "upstream_error";
    return errorResponse("departure_unavailable", message === "upstream_401" ? "Transport for NSW rejected the server API key." : "Could not load departures from Transport for NSW.", message === "upstream_401" ? 502 : 503);
  }
}
