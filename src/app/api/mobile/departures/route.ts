import { departuresAt, errorResponse, apiKey } from "../shared";

export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const url = new URL(request.url);
  const station = url.searchParams.get("station")?.trim();
  if (!station) return errorResponse("missing_station", "Provide a station name or stop ID.", 400);
  if (!apiKey()) return errorResponse("missing_api_key", "Live Transport for NSW data is unavailable because the server API key is not configured.", 503);
  try {
    const result = await departuresAt(station, undefined, undefined, 40);
    return Response.json({ journeys: result.journeys }, { headers: { "Cache-Control": "public, s-maxage=15, stale-while-revalidate=60" } });
  } catch (error) {
    const message = error instanceof Error ? error.message : "upstream_error";
    return errorResponse("departure_unavailable", message === "upstream_401" ? "Transport for NSW rejected the server API key." : "Could not load departures from Transport for NSW.", message === "upstream_401" ? 502 : 503);
  }
}
