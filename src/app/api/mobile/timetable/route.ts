import { apiKey, asTfDate, departuresAt, errorResponse } from "../shared";

export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const station = params.get("station")?.trim();
  const rawDate = params.get("date")?.trim() ?? "";
  if (!station || !rawDate) return errorResponse("missing_parameters", "Provide station and date (YYYY-MM-DD).", 400);
  const date = asTfDate(rawDate);
  if (!date) return errorResponse("invalid_date", "Date must use YYYY-MM-DD format.", 400);
  if (!apiKey()) return errorResponse("missing_api_key", "Published timetable data is unavailable because the server API key is not configured.", 503);
  try {
    // Departure Monitor returns at most 150 items here. The response is a useful
    // day's board, but not a guarantee of every service when the station exceeds that cap.
    const result = await departuresAt(station, date, "00:00", 150);
    return Response.json({ station: result.station, date: `${date.slice(0, 4)}-${date.slice(4, 6)}-${date.slice(6)}`, journeys: result.journeys, completeness: "capped", limit: 150 }, { headers: { "Cache-Control": "public, s-maxage=300, stale-while-revalidate=900" } });
  } catch {
    return errorResponse("timetable_unavailable", "Could not load this date's published departure data from Transport for NSW.", 503);
  }
}
