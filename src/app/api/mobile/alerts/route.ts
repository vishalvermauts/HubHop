import { apiKey, errorResponse, serviceAlerts } from "../shared";

export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  if (!apiKey()) {
    return errorResponse(
      "missing_api_key",
      "Service alerts are unavailable because the server API key is not configured.",
      503,
    );
  }
  const line = new URL(request.url).searchParams.get("line")?.trim() || undefined;
  try {
    const alerts = await serviceAlerts(line);
    return Response.json(
      { alerts, fetchedAt: Date.now() },
      { headers: { "Cache-Control": "public, s-maxage=60, stale-while-revalidate=300" } },
    );
  } catch {
    return errorResponse(
      "alerts_unavailable",
      "Could not load service alerts from Transport for NSW.",
      503,
    );
  }
}
