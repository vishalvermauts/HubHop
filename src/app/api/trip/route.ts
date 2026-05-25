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
  const timeOffset = parseInt(searchParams.get("timeOffset") ?? "0", 10);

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

  let timeParams = "";
  if (timeOffset !== 0) {
    const targetDate = new Date(Date.now() + timeOffset * 60 * 1000);
    const parts = new Intl.DateTimeFormat("en-AU", {
      timeZone: "Australia/Sydney",
      year: "numeric", month: "2-digit", day: "2-digit",
      hour: "2-digit", minute: "2-digit", hour12: false
    }).formatToParts(targetDate);
    
    const get = (type: string) => parts.find(p => p.type === type)?.value ?? "00";
    const yyyymmdd = `${get("year")}${get("month")}${get("day")}`;
    const hhmm = `${get("hour") === "24" ? "00" : get("hour")}${get("minute")}`;
    timeParams = `&depArrMacro=dep&itdDate=${yyyymmdd}&itdTime=${hhmm}`;
  }

  try {
    // 1. Fetch static trips FIRST
    const tripResponse = await fetch(
      `https://api.transport.nsw.gov.au/v1/tp/trip?outputFormat=rapidJSON&version=10.2.1.42&type_origin=any&name_origin=${encodeURIComponent(originId)}&type_destination=any&name_destination=${encodeURIComponent(destinationId)}&calcNumberOfTrips=10&excludedModes=11${timeParams}`,
      { method: "GET", cache: "no-store", headers, next: { revalidate: 0 } }
    );
    const tripData = await tripResponse.json();
    const journeys = tripData.journeys || [];

    // 2. Dynamic Feed Resolution
    const requiredFeeds = new Set<string>();
    journeys.forEach((journey: any) => {
      journey.legs?.forEach((leg: any) => {
        const pClass = leg.transportation?.product?.class;
        if (pClass === 1) requiredFeeds.add("sydneytrains");
        else if (pClass === 2) requiredFeeds.add("metro");
        else if (pClass === 4) requiredFeeds.add("lightrail");
        else if (pClass === 5 || pClass === 6) requiredFeeds.add("buses");
        else if (pClass === 9) requiredFeeds.add("ferries");
        else if (pClass === 3) requiredFeeds.add("nswtrains");
      });
    });

    if (requiredFeeds.size === 0) requiredFeeds.add("sydneytrains"); // Safe fallback

    // 3. Parallel Unified Fetching with 1800ms Strict Timeout Gate
    const fetchWithTimeout = async (url: string) => {
      const controller = new AbortController();
      const timeoutId = setTimeout(() => controller.abort(), 1800);
      try {
        const res = await fetch(url, { method: "GET", cache: "no-store", headers, signal: controller.signal });
        clearTimeout(timeoutId);
        if (!res.ok) return null;
        const buf = await res.arrayBuffer();
        return GtfsRealtimeBindings.transit_realtime.FeedMessage.decode(Buffer.from(buf));
      } catch (err) {
        clearTimeout(timeoutId);
        return null; // Gracefully abort lagging feeds
      }
    };

    const gtfsPromises: Promise<any>[] = [];
    const vpPromises: Promise<any>[] = [];
    requiredFeeds.forEach((feedName) => {
      gtfsPromises.push(fetchWithTimeout(`https://api.transport.nsw.gov.au/v2/gtfs/realtime/${feedName}`));
      vpPromises.push(fetchWithTimeout(`https://api.transport.nsw.gov.au/v2/gtfs/vehiclepos/${feedName}`));
    });

    const [gtfsResults, vpResults] = await Promise.all([
      Promise.all(gtfsPromises),
      Promise.all(vpPromises)
    ]);

    let allEntities: any[] = [];
    gtfsResults.forEach((f) => { if (f?.entity) allEntities = allEntities.concat(f.entity); });

    let allVpEntities: any[] = [];
    vpResults.forEach((f) => { if (f?.entity) allVpEntities = allVpEntities.concat(f.entity); });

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

        // Skip non-transit or walking legs
        const pClass = leg.transportation?.product?.class;
        if (!pClass || pClass === 100 || pClass === 99) return;

        const apiTargetId = leg.transportation?.properties?.RealtimeTripId || "";
        const routeName = leg.transportation?.name || leg.transportation?.number || "";

        // Scan unified GTFS-rt array using the adaptive wildcard net
        const matchedEntity = allEntities.find((entity) => {
          if (!entity.tripUpdate) return false;
          const gtfsTripId = entity.tripUpdate.trip.tripId || "";

          if (apiTargetId) {
            const baseGtfsId = gtfsTripId.split(".")[0].split("-")[0].split("_")[0];
            const baseApiId = apiTargetId.split(".")[0].split("-")[0].split("_")[0];
            if (baseGtfsId === baseApiId && baseApiId.length > 0) return true;
          }

          // STAGE 6: Loosen Bus Matching Identifiers (Fuzzy Match)
          if ((pClass === 5 || pClass === 6) && routeName) {
            const gtfsRouteId = entity.tripUpdate.trip.routeId || "";
            if (gtfsRouteId.includes(routeName) || routeName.includes(gtfsRouteId)) {
              const tripStartTime = entity.tripUpdate.trip.startTime;
              if (tripStartTime && leg.origin.departureTimePlanned) {
                const depDate = new Date(leg.origin.departureTimePlanned);
                const depHour = depDate.getHours();
                const depMin = depDate.getMinutes();
                const [tHour, tMin] = tripStartTime.split(":").map(Number);
                
                const diffMins = Math.abs((depHour * 60 + depMin) - (tHour * 60 + tMin));
                if (diffMins <= 30) return true;
              }
            }
          }
          return false;
        });

      if (matchedEntity?.tripUpdate) {
        const gtfsTripId = matchedEntity.tripUpdate.trip.tripId;
        
        // Find vehicle entity that matches the same trip to extract occupancy
        const vehicleEntity = allEntities.find((e) => 
          e.vehicle?.trip?.tripId === gtfsTripId
        );
        
        const occupancyStatus = vehicleEntity?.vehicle?.occupancyStatus ?? matchedEntity.vehicle?.occupancyStatus;
        if (occupancyStatus !== undefined && occupancyStatus !== null) {
          leg.occupancyStatus = occupancyStatus;
        }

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

      // STAGE 5 & 6: Match VehiclePositions for Live Map Tracking
      const vpEntity = allVpEntities.find((entity) => {
        if (!entity.vehicle || !entity.vehicle.trip) return false;
        const vpTripId = entity.vehicle.trip.tripId || "";
        
        if (apiTargetId) {
          const baseVpId = vpTripId.split(".")[0].split("-")[0].split("_")[0];
          const baseApiId = apiTargetId.split(".")[0].split("-")[0].split("_")[0];
          if (baseVpId === baseApiId && baseApiId.length > 0) return true;
        }

        // Fuzzy Bus Vehicle Match
        if ((pClass === 5 || pClass === 6) && routeName) {
          const gtfsRouteId = entity.vehicle.trip.routeId || "";
          if (gtfsRouteId.includes(routeName) || routeName.includes(gtfsRouteId)) {
            const tripStartTime = entity.vehicle.trip.startTime;
            if (tripStartTime && leg.origin.departureTimePlanned) {
              const depDate = new Date(leg.origin.departureTimePlanned);
              const depHour = depDate.getHours();
              const depMin = depDate.getMinutes();
              const [tHour, tMin] = tripStartTime.split(":").map(Number);
              const diffMins = Math.abs((depHour * 60 + depMin) - (tHour * 60 + tMin));
              if (diffMins <= 30) return true;
            }
          }
        }
        return false;
      });

      if (vpEntity?.vehicle?.position) {
        leg.liveVehicleLocation = {
          latitude: vpEntity.vehicle.position.latitude,
          longitude: vpEntity.vehicle.position.longitude,
          bearing: vpEntity.vehicle.position.bearing,
        };
      }
    });

    return journey;
  });

    // 4. Stale Departure Filtering (only if we are looking at 'now', otherwise allow past departures)
    const nowMs = Date.now();
    const upcomingJourneys = processedJourneys.filter((journey: any) => {
      if (timeOffset < 0) return true; // Don't filter out stale trips if looking back in time

      const firstLeg = journey.legs?.[0];
      if (!firstLeg) return false;
      
      const depTimeIso = firstLeg.origin?.departureTimeEstimated || firstLeg.origin?.departureTimePlanned;
      if (!depTimeIso) return true; // Keep if no time is provided
      
      const depTimeMs = new Date(depTimeIso).getTime();
      const deltaMs = depTimeMs - nowMs;
      
      // Drop if departed more than 30 seconds ago
      return deltaMs >= -30000;
    });

    // Slice to exactly 6 upcoming connections
    return NextResponse.json({ journeys: upcomingJourneys.slice(0, 6) });
  } catch (error) {
    console.error("[trip] API error:", error);
    return NextResponse.json({ error: "Upstream API timeout or pipeline failure" }, { status: 500 });
  }
}
