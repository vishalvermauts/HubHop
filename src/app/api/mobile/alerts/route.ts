import { serviceAlerts } from "../shared";

export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const line = new URL(request.url).searchParams.get("line")?.trim() || undefined;
  const alerts = await serviceAlerts(line);
  return Response.json(
    { alerts, fetchedAt: Date.now() },
    { headers: { "Cache-Control": "no-store" } },
  );
}
