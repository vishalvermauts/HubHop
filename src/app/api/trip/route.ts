import { NextRequest, NextResponse } from "next/server";
import { getMockTrip } from "@/utils/mockData";
import GtfsRealtimeBindings from "gtfs-realtime-bindings";
import { PROTOTYPE_DISTANCE_MATRIX } from "@/utils/fareCalculator";

export const dynamic = "force-dynamic";

function isKeyMissing(): boolean {
  const key = process.env.TFNSW_API_KEY;
  return (
    !key ||
    key.trim() === "" ||
    key.startsWith("YOUR_") ||
    key === "PLACEHOLDER" ||
    key === "undefined" ||
    key === "your_actual_tfnsw_open_data_token"
  );
}

export async function GET(req: NextRequest) {
  const { searchParams } = new URL(req.url);
  const originId = searchParams.get("originId") ?? "";
  const destinationId = searchParams.get("destinationId") ?? "";

  if (!originId || !destinationId) {
    return NextResponse.json({ error: "Missing originId or destinationId" }, { status: 400 });
  }

  if (isKeyMissing()) {
    const mock = getMockTrip(originId, destinationId);
    return NextResponse.json(mock, { headers: { "X-HubHop-Mode": "mock" } });
  }

  const apiKey = process.env.TFNSW_API_KEY;

  const headers = {
    Authorization: `apikey ${apiKey}`,
    "Cache-Control": "no-cache, no-store, must-revalidate",
    Pragma: "no-cache",
  };

  try {
    // 1. Concurrent Pipeline Architecture
    const [tripResponse, gtfsResponse] = await Promise.all([
      fetch(
        `https://api.transport.nsw.gov.au/v1/tp/trip?outputFormat=rapidJSON&version=10.2.1.42&type_origin=any&name_origin=${encodeURIComponent(originId)}&type_destination=any&name_destination=${encodeURIComponent(destinationId)}&calcNumberOfTrips=5&excludedModes=11`,
        { method: "GET", cache: "no-store", headers, next: { revalidate: 0 } }
      ),
      fetch(
        "https://api.transport.nsw.gov.au/v2/gtfs/realtime/sydneytrains",
        { method: "GET", cache: "no-store", headers, next: { revalidate: 0 } }
      ),
    ]);

    const tripData = await tripResponse.json();
    const arrayBuffer = await gtfsResponse.arrayBuffer();
    
    // 2. Protocol Buffer Binary Decoding
    const feed = GtfsRealtimeBindings.transit_realtime.FeedMessage.decode(Buffer.from(arrayBuffer));
    const journeys = tripData.journeys || [];

    // 3. Array Orchestration & Adaptive Matching Loop
    const processedJourneys = journeys.map((journey: any) => {
      // Safely extract explicit track distances for all legs
      journey.legs?.forEach((leg: any) => {
        let rawDistanceMeters = leg.properties?.distance;
        
        // Smart fallback logic if track distance is missing or zero
        if (!rawDistanceMeters) {
          const originClean = leg.origin?.name?.replace(/,.*$/, "").trim() || "Unknown";
          const destClean = leg.destination?.name?.replace(/,.*$/, "").trim() || "Unknown";
          
          const matrixDistKm = PROTOTYPE_DISTANCE_MATRIX[originClean]?.[destClean];
          if (matrixDistKm !== undefined) {
            // Prioritize matrix true distance if available
            rawDistanceMeters = matrixDistKm * 1000;
          } else {
            // Global safety catch: Default to 25km (Band 3) to avoid NaN
            rawDistanceMeters = 25000;
          }
        }
        
        leg.distance = rawDistanceMeters;
      });

      const leg = journey.legs?.[0];
      if (!leg || leg.transportation?.product?.class !== 1) return journey;

      const apiTargetId = leg.transportation?.properties?.RealtimeTripId || "";
      if (!apiTargetId) return journey;

      // Scan decoded GTFS-rt array using the adaptive wildcard net
      const matchedEntity = feed.entity.find((entity) => {
        if (!entity.tripUpdate) return false;
        const gtfsTripId = entity.tripUpdate.trip.tripId || "";

        // Strategy: Verify the service head (first 9 chars) and the unique run suffix (last 8 chars)
        // This safely cuts straight through the intermediate day-modifier variations.
        const prefixMatch = gtfsTripId.substring(0, 9) === apiTargetId.substring(0, 9);
        const suffixMatch = gtfsTripId.slice(-8) === apiTargetId.slice(-8);

        return prefixMatch && suffixMatch;
      });

      if (matchedEntity?.tripUpdate) {
        // Find the active platform sensor coordinate matching your station ID
        const stopUpdate = matchedEntity.tripUpdate.stopTimeUpdate?.find(
          (update: any) => update.stopId === leg.origin.id || update.stopId?.includes(originId)
        );

        // Extract raw real-time delay integer from the binary stream
        const delaySecs = stopUpdate?.departure?.delay || stopUpdate?.arrival?.delay || 0;

        if (delaySecs !== 0) {
          const plannedDep = new Date(leg.origin.departureTimePlanned);
          const plannedArr = new Date(leg.destination.arrivalTimePlanned);

          // Mathematically re-inject binary telemetry back into the schedule properties
          leg.origin.departureTimeEstimated = new Date(plannedDep.getTime() + delaySecs * 1000).toISOString();
          leg.destination.arrivalTimeEstimated = new Date(plannedArr.getTime() + delaySecs * 1000).toISOString();
          leg.origin.delay = delaySecs;
          leg.realtimeStatus = ["DELAYED"];
        }
      }

      return journey;
    });

    return NextResponse.json({ journeys: processedJourneys });
  } catch (error) {
    console.error("[trip] API error:", error);
    return NextResponse.json({ error: "Upstream API timeout or pipeline failure" }, { status: 500 });
  }
}
