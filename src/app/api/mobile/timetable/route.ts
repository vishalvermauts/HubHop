import {
  apiKey,
  asTfDate,
  departuresAt,
  errorResponse,
  StopNotFoundError,
  sydneyDateAndTimeFromIso,
} from "../shared";

export const dynamic = "force-dynamic";

const TIME_HHMM_RE = /^([01]\d|2[0-3]):([0-5]\d)$/;

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const station = params.get("station")?.trim();
  const rawDate = params.get("date")?.trim() ?? "";
  if (!station || !rawDate) return errorResponse("missing_parameters", "Provide station and date (YYYY-MM-DD).", 400);
  const date = asTfDate(rawDate);
  if (!date) return errorResponse("invalid_date", "Date must use YYYY-MM-DD format.", 400);

  const rawTime = params.get("time")?.trim();
  if (params.has("time") && rawTime && !TIME_HHMM_RE.test(rawTime)) {
    return errorResponse("invalid_time", "Time must use HH:mm format.", 400);
  }
  const requestedTime = rawTime && TIME_HHMM_RE.test(rawTime) ? rawTime : "00:00";

  if (!apiKey()) return errorResponse("missing_api_key", "Published timetable data is unavailable because the server API key is not configured.", 503);
  try {
    const formattedDate = `${date.slice(0, 4)}-${date.slice(4, 6)}-${date.slice(6)}`;
    const result = await departuresAt(station, date, requestedTime, 150);
    const journeys = result.journeys.filter((j) => {
      const parts = sydneyDateAndTimeFromIso(j.departure ?? j.expected);
      return parts?.date === formattedDate;
    });
    const lastRawParts = sydneyDateAndTimeFromIso(result.lastRawDeparture);
    const isCapped = result.rawStopEventCount >= 150 && lastRawParts?.date === formattedDate;
    const lastReturned = journeys.at(-1);
    const lastReturnedParts = lastReturned
      ? sydneyDateAndTimeFromIso(lastReturned.departure ?? lastReturned.expected)
      : null;
    const nextTime = isCapped && lastReturnedParts ? lastReturnedParts.time : null;
    const completeness = isCapped && nextTime !== null ? "capped" : "complete";

    return Response.json(
      {
        station: result.station,
        date: formattedDate,
        requestedTime,
        journeys,
        completeness,
        limit: 150,
        nextTime,
      },
      { headers: { "Cache-Control": "public, s-maxage=300, stale-while-revalidate=900" } },
    );
  } catch (error) {
    if (error instanceof StopNotFoundError) {
      return errorResponse("stop_not_found", error.message, 404);
    }
    return errorResponse("timetable_unavailable", "Could not load this date's published departure data from Transport for NSW.", 503);
  }
}
