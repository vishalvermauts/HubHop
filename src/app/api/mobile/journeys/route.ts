import { apiKey, applyExactTripUpdates, errorResponse, StopNotFoundError, tripJourneys, type TransitMode } from "../shared";

export const dynamic = "force-dynamic";

const ALLOWED_MODES = new Set<TransitMode>(["train", "metro", "lightRail", "bus", "ferry"]);

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const from = params.get("from")?.trim();
  const to = params.get("to")?.trim();
  if (!from || !to) return errorResponse("missing_route", "Provide both from and to as a stop name or stop ID.", 400);
  if (!apiKey()) return errorResponse("missing_api_key", "Live Transport for NSW data is unavailable because the server API key is not configured.", 503);
  const date = params.get("date") ?? undefined;
  const time = params.get("time") ?? undefined;
  const arriveBy = /^(true|1|yes)$/i.test(params.get("arriveBy") ?? "");
  const rawMode = params.get("mode")?.trim() as TransitMode | undefined;
  const onlyMode = rawMode && ALLOWED_MODES.has(rawMode) ? rawMode : undefined;
  try {
    const planned = await tripJourneys(from, to, date, time, arriveBy, 8, onlyMode);
    let timeout: ReturnType<typeof setTimeout> | undefined;
    try {
      // Trip planning already includes TfNSW estimates. Limit the wait for optional GTFS updates.
      const journeys = await Promise.race([
        applyExactTripUpdates(planned).catch(() => planned),
        new Promise<typeof planned>(resolve => { timeout = setTimeout(resolve, 650, planned); }),
      ]);
      return Response.json({ journeys }, { headers: { "Cache-Control": "public, s-maxage=20, stale-while-revalidate=60" } });
    } finally {
      clearTimeout(timeout);
    }
  } catch (error) {
    if (error instanceof StopNotFoundError) return errorResponse("stop_not_found", error.message, 404);
    const message = error instanceof Error ? error.message : "upstream_error";
    if (message === "invalid_date") return errorResponse("invalid_date", "Date must be a valid ISO date or timestamp.", 400);
    return errorResponse("journeys_unavailable", "Could not plan this journey with Transport for NSW.", 503);
  }
}
