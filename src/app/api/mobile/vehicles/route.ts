import { apiKey, errorResponse, liveVehicles, type TransitMode, type VehicleBbox } from "../shared";

export const dynamic = "force-dynamic";

function parseBbox(params: URLSearchParams): { bbox?: VehicleBbox; error?: string } {
  const keys = ["minLat", "maxLat", "minLon", "maxLon"] as const;
  const present = keys.filter((k) => params.has(k));
  if (present.length === 0) return {};
  if (present.length < 4) {
    return { error: "Provide all four bounding box parameters: minLat, maxLat, minLon, maxLon." };
  }

  const rawMinLat = params.get("minLat")?.trim() ?? "";
  const rawMaxLat = params.get("maxLat")?.trim() ?? "";
  const rawMinLon = params.get("minLon")?.trim() ?? "";
  const rawMaxLon = params.get("maxLon")?.trim() ?? "";
  if (!rawMinLat || !rawMaxLat || !rawMinLon || !rawMaxLon) {
    return { error: "Bounding box parameters must be non-empty numbers." };
  }

  const minLat = Number(rawMinLat);
  const maxLat = Number(rawMaxLat);
  const minLon = Number(rawMinLon);
  const maxLon = Number(rawMaxLon);
  if (
    !Number.isFinite(minLat) ||
    !Number.isFinite(maxLat) ||
    !Number.isFinite(minLon) ||
    !Number.isFinite(maxLon) ||
    Math.abs(minLat) > 90 ||
    Math.abs(maxLat) > 90 ||
    Math.abs(minLon) > 180 ||
    Math.abs(maxLon) > 180 ||
    minLat >= maxLat ||
    minLon >= maxLon
  ) {
    return { error: "Provide a valid WGS84 bounding box with minLat < maxLat and minLon < maxLon." };
  }

  return { bbox: { minLat, maxLat, minLon, maxLon } };
}

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const rawMode = params.get("mode")?.trim().toLowerCase();
  const modeMap: Record<string, TransitMode> = {
    train: "train",
    bus: "bus",
    metro: "metro",
    ferry: "ferry",
    lightrail: "lightRail",
    light_rail: "lightRail",
  };
  if (rawMode && !modeMap[rawMode]) {
    return errorResponse("invalid_mode", "Mode must be train, metro, lightRail, ferry, or bus.", 400);
  }
  const tripId = params.get("tripId")?.trim() || undefined;
  const mode = rawMode ? modeMap[rawMode] : undefined;

  const { bbox, error: bboxError } = parseBbox(params);
  if (bboxError) return errorResponse("invalid_bbox", bboxError, 400);

  let limit = 120;
  if (params.has("limit")) {
    const rawLimit = params.get("limit")?.trim() ?? "";
    const parsed = Number(rawLimit);
    if (!rawLimit || !Number.isFinite(parsed) || parsed < 1) {
      return errorResponse("invalid_limit", "Limit must be a positive integer.", 400);
    }
    limit = Math.max(1, Math.min(200, Math.trunc(parsed)));
  }

  if (!apiKey()) {
    return errorResponse(
      "missing_api_key",
      "Live vehicle locations are unavailable because the server API key is not configured.",
      503,
    );
  }

  try {
    const snapshot = await liveVehicles(mode, tripId, { bbox, limit });
    return Response.json(snapshot, {
      headers: {
        "Cache-Control": tripId ? "no-store" : "public, max-age=10, s-maxage=15, stale-while-revalidate=30",
      },
    });
  } catch {
    return errorResponse("vehicles_unavailable", "Transport for NSW vehicle feeds could not be loaded.", 503);
  }
}
