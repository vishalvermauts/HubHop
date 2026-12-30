import { apiKey, errorResponse, liveVehicles } from "../shared";

export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const rawMode = params.get("mode")?.trim().toLowerCase();
  if (rawMode && rawMode !== "train" && rawMode !== "bus") return errorResponse("invalid_mode", "Mode must be train or bus.", 400);
  const tripId = params.get("tripId")?.trim() || undefined;
  const mode = rawMode as "train" | "bus" | undefined;
  if (!apiKey()) return errorResponse("missing_api_key", "Live vehicle locations are unavailable because the server API key is not configured.", 503);
  try {
    const snapshot = await liveVehicles(mode, tripId);
    return Response.json(snapshot, { headers: { "Cache-Control": "no-store" } });
  } catch {
    return errorResponse("vehicles_unavailable", "Transport for NSW vehicle feeds could not be loaded.", 503);
  }
}
