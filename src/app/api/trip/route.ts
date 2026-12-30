import { NextRequest, NextResponse } from "next/server";
import { getMockTrip } from "@/utils/mockData";
import GtfsRealtimeBindings from "gtfs-realtime-bindings";
import { PROTOTYPE_DISTANCE_MATRIX } from "@/utils/fareCalculator";
import type { Journey, TripLeg, TripResponse } from "@/types/tfnsw";

export const dynamic = "force-dynamic";

type FeedMessage = GtfsRealtimeBindings.transit_realtime.FeedMessage;
type FeedEntity = GtfsRealtimeBindings.transit_realtime.IFeedEntity;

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
  const rawOffset = searchParams.get("timeOffset");
  const parsedOffset = rawOffset !== null ? Number.parseInt(rawOffset, 10) : 0;
  if (rawOffset !== null && (parsedOffset === Infinity || parsedOffset === -Infinity)) {
    return NextResponse.json({ error: "timeOffset out of range" }, { status: 400 });
  }
  const timeOffset = Number.isFinite(parsedOffset) ? parsedOffset : 0;

  if (!originId || !destinationId) {
    return NextResponse.json({ error: "Missing originId or destinationId" }, { status: 400 });
  }

  if (Math.abs(timeOffset) > 525_600) {
    return NextResponse.json({ error: "timeOffset out of range" }, { status: 400 });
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
    let timeParams = "";
    if (timeOffset !== 0) {
      const targetDate = new Date(Date.now() + timeOffset * 60 * 1000);
      if (!Number.isFinite(targetDate.getTime())) {
        return NextResponse.json({ error: "timeOffset out of range" }, { status: 400 });
      }
      const parts = new Intl.DateTimeFormat("en-AU", {
        timeZone: "Australia/Sydney",
        year: "numeric", month: "2-digit", day: "2-digit",
        hour: "2-digit", minute: "2-digit", hour12: false,
      }).formatToParts(targetDate);

      const get = (type: string) => parts.find((p) => p.type === type)?.value ?? "00";
      const yyyymmdd = `${get("year")}${get("month")}${get("day")}`;
      const hhmm = `${get("hour") === "24" ? "00" : get("hour")}${get("minute")}`;
      timeParams = `&depArrMacro=dep&itdDate=${yyyymmdd}&itdTime=${hhmm}`;
    }

    // 1. Fetch static trips FIRST
    const tripController = new AbortController();
    const tripTimeoutId = setTimeout(() => tripController.abort(), 8000);
    let tripResponse: Response;
    try {
      tripResponse = await fetch(
        `https://api.transport.nsw.gov.au/v1/tp/trip?outputFormat=rapidJSON&coordOutputFormat=EPSG:4326&version=10.2.1.42&type_origin=any&name_origin=${encodeURIComponent(originId)}&type_destination=any&name_destination=${encodeURIComponent(destinationId)}&calcNumberOfTrips=10&excludedModes=11${timeParams}`,
        { method: "GET", cache: "no-store", headers, next: { revalidate: 0 }, signal: tripController.signal },
      );
    } finally {
      clearTimeout(tripTimeoutId);
    }

    if (!tripResponse.ok) {
      return NextResponse.json(
        { error: `Transport for NSW trip API returned ${tripResponse.status}` },
        { status: tripResponse.status === 401 ? 502 : 503 },
      );
    }

    const tripData = (await tripResponse.json()) as TripResponse;
    const journeys: Journey[] = tripData.journeys ?? [];

    // 2. Dynamic Feed Resolution
    const requiredFeeds = new Set<string>();
    journeys.forEach((journey: Journey) => {
      journey.legs?.forEach((leg: TripLeg) => {
        const pClass = leg.transportation?.product?.class;
        if (pClass === 1) requiredFeeds.add("sydneytrains");
        else if (pClass === 2) requiredFeeds.add("metro");
        else if (pClass === 4) requiredFeeds.add("lightrail");
        else if (pClass === 5 || pClass === 6) requiredFeeds.add("buses");
        else if (pClass === 9) requiredFeeds.add("ferries");
        else if (pClass === 3) requiredFeeds.add("nswtrains");
      });
    });

    if (requiredFeeds.size === 0) requiredFeeds.add("sydneytrains");

    // 3. Parallel Unified Fetching with 1800ms Strict Timeout Gate
    const fetchWithTimeout = async (url: string): Promise<FeedMessage | null> => {
      const controller = new AbortController();
      const timeoutId = setTimeout(() => controller.abort(), 1800);
      try {
        const res = await fetch(url, { method: "GET", cache: "no-store", headers, signal: controller.signal });
        clearTimeout(timeoutId);
        if (!res.ok) return null;
        const buf = await res.arrayBuffer();
        return GtfsRealtimeBindings.transit_realtime.FeedMessage.decode(Buffer.from(buf));
      } catch {
        clearTimeout(timeoutId);
        return null;
      }
    };

    const gtfsPromises: Promise<FeedMessage | null>[] = [];
    const vpPromises: Promise<FeedMessage | null>[] = [];
    requiredFeeds.forEach((feedName) => {
      gtfsPromises.push(fetchWithTimeout(`https://api.transport.nsw.gov.au/v2/gtfs/realtime/${feedName}`));
      vpPromises.push(fetchWithTimeout(`https://api.transport.nsw.gov.au/v2/gtfs/vehiclepos/${feedName}`));
    });

    const [gtfsResults, vpResults] = await Promise.all([
      Promise.all(gtfsPromises),
      Promise.all(vpPromises),
    ]);

    let allEntities: FeedEntity[] = [];
    gtfsResults.forEach((f) => {
      if (f?.entity) allEntities = allEntities.concat(f.entity);
    });

    let allVpEntities: FeedEntity[] = [];
    vpResults.forEach((f) => {
      if (f?.entity) allVpEntities = allVpEntities.concat(f.entity);
    });

    // 4. Array Orchestration & Adaptive Matching Loop
    const processedJourneys = journeys.map((journey: Journey) => {
      journey.legs?.forEach((leg: TripLeg) => {
        let rawDistanceMeters = typeof leg.properties?.distance === "number" ? leg.properties.distance : 0;

        if (!rawDistanceMeters) {
          const originClean = leg.origin?.name?.replace(/,.*$/, "").trim() || "Unknown";
          const destClean = leg.destination?.name?.replace(/,.*$/, "").trim() || "Unknown";

          const matrixDistKm = PROTOTYPE_DISTANCE_MATRIX[originClean]?.[destClean];
          if (matrixDistKm !== undefined) {
            rawDistanceMeters = matrixDistKm * 1000;
          } else {
            rawDistanceMeters = 25000;
          }
        }

        leg.distance = rawDistanceMeters;

        const pClass = leg.transportation?.product?.class;
        if (!pClass || pClass === 100 || pClass === 99) return;

        const apiTargetId = leg.transportation?.properties?.RealtimeTripId || "";
        const routeName = leg.transportation?.name || leg.transportation?.number || "";

        const matchedEntity = allEntities.find((entity) => {
          if (!entity.tripUpdate) return false;
          const gtfsTripId = entity.tripUpdate.trip?.tripId || "";

          if (apiTargetId) {
            const baseGtfsId = gtfsTripId.split(".")[0].split("-")[0].split("_")[0];
            const baseApiId = apiTargetId.split(".")[0].split("-")[0].split("_")[0];
            if (baseGtfsId === baseApiId && baseApiId.length > 0) return true;
          }

          if ((pClass === 5 || pClass === 6) && routeName) {
            const gtfsRouteId = entity.tripUpdate.trip?.routeId || "";
            if (gtfsRouteId.includes(routeName) || routeName.includes(gtfsRouteId)) {
              const tripStartTime = entity.tripUpdate.trip?.startTime;
              if (tripStartTime && leg.origin?.departureTimePlanned) {
                const depDate = new Date(leg.origin.departureTimePlanned);
                if (!Number.isNaN(depDate.getTime())) {
                  const depHour = depDate.getHours();
                  const depMin = depDate.getMinutes();
                  const [tHour, tMin] = tripStartTime.split(":").map(Number);

                  const diffMins = Math.abs((depHour * 60 + depMin) - (tHour * 60 + tMin));
                  if (diffMins <= 30) return true;
                }
              }
            }
          }
          return false;
        });

        if (matchedEntity?.tripUpdate) {
          const gtfsTripId = matchedEntity.tripUpdate.trip?.tripId;

          const vehicleEntity = allEntities.find((e) =>
            Boolean(gtfsTripId) && e.vehicle?.trip?.tripId === gtfsTripId,
          );

          const occupancyStatus = vehicleEntity?.vehicle?.occupancyStatus ?? matchedEntity.vehicle?.occupancyStatus;
          if (occupancyStatus !== undefined && occupancyStatus !== null) {
            leg.occupancyStatus = Number(occupancyStatus);
          }

          const stopUpdate = matchedEntity.tripUpdate.stopTimeUpdate?.find(
            (update) => update.stopId === leg.origin?.id || Boolean(update.stopId?.includes(originId)),
          );

          const delaySecs = stopUpdate?.departure?.delay ?? stopUpdate?.arrival?.delay ?? 0;

          if (delaySecs !== 0) {
            const plannedDepMs = leg.origin?.departureTimePlanned ? Date.parse(leg.origin.departureTimePlanned) : NaN;
            const plannedArrMs = leg.destination?.arrivalTimePlanned ? Date.parse(leg.destination.arrivalTimePlanned) : NaN;

            if (Number.isFinite(plannedDepMs) && leg.origin) {
              leg.origin.departureTimeEstimated = new Date(plannedDepMs + delaySecs * 1000).toISOString();
              leg.origin.delay = delaySecs;
              leg.realtimeStatus = ["DELAYED"];
            }
            if (Number.isFinite(plannedArrMs) && leg.destination) {
              leg.destination.arrivalTimeEstimated = new Date(plannedArrMs + delaySecs * 1000).toISOString();
            }
          }
        }

        const vpEntity = allVpEntities.find((entity) => {
          if (!entity.vehicle || !entity.vehicle.trip) return false;
          const vpTripId = entity.vehicle.trip.tripId || "";

          if (apiTargetId) {
            const baseVpId = vpTripId.split(".")[0].split("-")[0].split("_")[0];
            const baseApiId = apiTargetId.split(".")[0].split("-")[0].split("_")[0];
            if (baseVpId === baseApiId && baseApiId.length > 0) return true;
          }

          if ((pClass === 5 || pClass === 6) && routeName) {
            const gtfsRouteId = entity.vehicle.trip.routeId || "";
            if (gtfsRouteId.includes(routeName) || routeName.includes(gtfsRouteId)) {
              const tripStartTime = entity.vehicle.trip.startTime;
              if (tripStartTime && leg.origin?.departureTimePlanned) {
                const depDate = new Date(leg.origin.departureTimePlanned);
                if (!Number.isNaN(depDate.getTime())) {
                  const depHour = depDate.getHours();
                  const depMin = depDate.getMinutes();
                  const [tHour, tMin] = tripStartTime.split(":").map(Number);
                  const diffMins = Math.abs((depHour * 60 + depMin) - (tHour * 60 + tMin));
                  if (diffMins <= 30) return true;
                }
              }
            }
          }
          return false;
        });

        if (vpEntity?.vehicle?.position) {
          leg.liveVehicleLocation = {
            latitude: vpEntity.vehicle.position.latitude,
            longitude: vpEntity.vehicle.position.longitude,
            bearing: vpEntity.vehicle.position.bearing ?? undefined,
          };
        }
      });

      return journey;
    });

    // 5. Stale Departure Filtering
    const nowMs = Date.now();
    const upcomingJourneys = processedJourneys.filter((journey: Journey) => {
      if (timeOffset < 0) return true;

      const firstLeg = journey.legs?.[0];
      if (!firstLeg) return false;

      const depTimeIso = firstLeg.origin?.departureTimeEstimated || firstLeg.origin?.departureTimePlanned;
      if (!depTimeIso) return true;

      const depTimeMs = new Date(depTimeIso).getTime();
      if (Number.isNaN(depTimeMs)) return true;
      const deltaMs = depTimeMs - nowMs;

      return deltaMs >= -30000;
    });

    return NextResponse.json({ journeys: upcomingJourneys.slice(0, 6) });
  } catch (error) {
    console.error("[trip] API error:", error);
    return NextResponse.json({ error: "Upstream API timeout or pipeline failure" }, { status: 500 });
  }
}
