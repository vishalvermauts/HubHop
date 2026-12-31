import { apiKey, errorResponse, nearbyStops } from "../shared";

export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const rawLat = params.get("lat")?.trim() ?? "";
  const rawLon = params.get("lon")?.trim() ?? "";
  const lat = Number(rawLat);
  const lon = Number(rawLon);
  if (
    !rawLat ||
    !rawLon ||
    !Number.isFinite(lat) ||
    !Number.isFinite(lon) ||
    Math.abs(lat) > 90 ||
    Math.abs(lon) > 180
  ) {
    return errorResponse("invalid_coordinates", "Provide valid latitude and longitude coordinates.", 400);
  }
  if (!apiKey()) return errorResponse("missing_api_key", "Nearby stops are unavailable because the server API key is not configured.", 503);
  try {
    const stops = await nearbyStops(lat, lon);
    return Response.json({ stops }, { headers: { "Cache-Control": "public, max-age=30, s-maxage=60, stale-while-revalidate=300" } });
  } catch {
    return errorResponse("nearby_unavailable", "Could not load nearby stops from Transport for NSW.", 503);
  }
}
