import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import GtfsRealtimeBindings from "gtfs-realtime-bindings";
import {
  applyExactTripUpdates,
  boardingPlatform,
  deriveVehicleLocationLabel,
  normalizeTripJourney,
  resetMobileCachesForTests,
  stripHtml,
} from "../src/app/api/mobile/shared";
import { GET as nearbyGet } from "../src/app/api/mobile/nearby/route";
import { GET as vehiclesGet } from "../src/app/api/mobile/vehicles/route";
import { GET as alertsGet } from "../src/app/api/mobile/alerts/route";
import { GET as departuresGet } from "../src/app/api/mobile/departures/route";
import { GET as journeysGet } from "../src/app/api/mobile/journeys/route";
import { GET as timetableGet } from "../src/app/api/mobile/timetable/route";
import { GET as stopFinderGet } from "../src/app/api/stop-finder/route";
import { GET as tripGet } from "@/app/api/trip/route";

describe("Mobile & Core Backend API Contracts", () => {
  const originalFetch = global.fetch;
  const originalKey = process.env.TFNSW_API_KEY;

  beforeEach(() => {
    process.env.TFNSW_API_KEY = "test-valid-tfnsw-key";
    resetMobileCachesForTests();
  });

  afterEach(() => {
    global.fetch = originalFetch;
    if (originalKey === undefined) {
      delete process.env.TFNSW_API_KEY;
    } else {
      process.env.TFNSW_API_KEY = originalKey;
    }
    vi.restoreAllMocks();
  });

  describe("Nearby Station Selection & Mode Metadata", () => {
    it("rejects empty, missing, or out-of-range coordinates with 400", async () => {
      const emptyParams = await nearbyGet(new Request("http://localhost/api/mobile/nearby?lat=&lon="));
      expect(emptyParams.status).toBe(400);

      const missingLon = await nearbyGet(new Request("http://localhost/api/mobile/nearby?lat=-33.88"));
      expect(missingLon.status).toBe(400);

      const outOfBounds = await nearbyGet(new Request("http://localhost/api/mobile/nearby?lat=-95&lon=151"));
      expect(outOfBounds.status).toBe(400);
    });

    it("queries max=200, deduplicates station children, avoids misclassifying 2xxxxx bus stops, and ranks hubs strictly by distance", async () => {
      let requestedUrl = "";
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        requestedUrl = input.toString();
        return {
          ok: true,
          json: async () => ({
            locations: [
              // Ordinary 6-digit street bus stop closer than hub
              {
                id: "200017",
                name: "George St opp Strand Arcade",
                coord: [-33.8695, 151.2072],
                modes: [5],
              },
              // Street bus stop 2
              {
                id: "202611",
                name: "Pitt St near Park St",
                coord: [-33.8732, 151.2081],
                modes: [5],
              },
              // Street bus stop 3 (should be trimmed by max 2 bus stops cap when hubs exist)
              {
                id: "200099",
                name: "Castlereagh St at Market St",
                coord: [-33.8712, 151.2091],
                modes: [5],
              },
              // Invalid MGA coordinates should be ignored
              {
                id: "999999",
                name: "Broken MGA Stop",
                coord: [3754769, 4889624],
                modes: [1],
              },
              // Parent station + child platform entries for Town Hall
              {
                id: "10101101",
                name: "Town Hall Station, Sydney",
                coord: [-33.8736, 151.2070],
                modes: [1, 5],
              },
              {
                id: "2000391",
                name: "Town Hall Station, Platform 1",
                coord: [-33.8734, 151.2069],
                modes: [1],
                parent: { id: "10101101", name: "Town Hall Station", type: "stop" },
              },
              // Closer Metro hub
              {
                id: "2000480",
                name: "Gadigal Metro Station",
                coord: [-33.8725, 151.2080],
                modes: [2],
              },
              // Ferry wharf hub
              {
                id: "2000462",
                name: "Circular Quay, Wharf 3",
                coord: [-33.8608, 151.2110],
                modes: [9],
              },
            ],
          }),
        } as unknown as Response;
      });

      const res = await nearbyGet(new Request("http://localhost/api/mobile/nearby?lat=-33.8720&lon=151.2075"));
      expect(res.status).toBe(200);
      expect(res.headers.get("Cache-Control")).toBe("public, max-age=30, s-maxage=60, stale-while-revalidate=300");

      const url = new URL(requestedUrl);
      expect(url.searchParams.get("max")).toBe("200");
      expect(url.searchParams.get("radius_1")).toBe("2500");

      const body = await res.json();
      expect(body.stops).toHaveLength(5); // 3 hubs + 2 closest bus stops

      // Closest hub is Gadigal Metro Station, then Town Hall Station (deduplicated), then Circular Quay Wharf 3
      expect(body.stops[0]).toMatchObject({
        id: "2000480",
        name: "Gadigal Metro Station",
        mode: "metro",
        modes: ["metro"],
        isHub: true,
      });
      expect(body.stops[1]).toMatchObject({
        id: "10101101",
        name: "Town Hall Station, Sydney",
        mode: "train",
        modes: ["train", "bus"],
        isHub: true,
      });
      expect(body.stops[2]).toMatchObject({
        id: "2000462",
        name: "Circular Quay, Wharf 3",
        mode: "ferry",
        modes: ["ferry"],
        isHub: true,
      });
      // Hubs sorted strictly by distanceMeters ascending
      expect(body.stops[0].distanceMeters).toBeLessThan(body.stops[1].distanceMeters);
      expect(body.stops[1].distanceMeters).toBeLessThan(body.stops[2].distanceMeters);

      // Ordinary 6-digit bus stops classified as bus, not hubs, and capped at 2 closest
      expect(body.stops[3]).toMatchObject({ id: "202611", mode: "bus", isHub: false });
      expect(body.stops[4]).toMatchObject({ id: "200099", mode: "bus", isHub: false });
      expect(body.stops[3].distanceMeters).toBeLessThanOrEqual(body.stops[4].distanceMeters);
    });

    it("returns up to 5 closest bus stops when no hub exists", async () => {
      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({
          locations: Array.from({ length: 8 }, (_, idx) => ({
            id: `2026${10 + idx}`,
            name: `Bondi Stop ${idx + 1}`,
            coord: [-33.8915 - idx * 0.001, 151.2767],
            modes: [5],
          })),
        }),
      } as unknown as Response);

      const res = await nearbyGet(new Request("http://localhost/api/mobile/nearby?lat=-33.8915&lon=151.2767"));
      expect(res.status).toBe(200);
      const body = await res.json();
      expect(body.stops).toHaveLength(5);
      expect(body.stops.every((s: { mode: string; isHub: boolean }) => s.mode === "bus" && !s.isHub)).toBe(true);
    });
  });

  describe("Vehicles Viewport Scoping & Sanitization", () => {
    it("validates bbox and limit parameters", async () => {
      const partialBbox = await vehiclesGet(new Request("http://localhost/api/mobile/vehicles?minLat=-34&maxLat=-33"));
      expect(partialBbox.status).toBe(400);

      const invertedBbox = await vehiclesGet(
        new Request("http://localhost/api/mobile/vehicles?minLat=-33&maxLat=-34&minLon=150&maxLon=152"),
      );
      expect(invertedBbox.status).toBe(400);

      const badLimit = await vehiclesGet(new Request("http://localhost/api/mobile/vehicles?limit=0"));
      expect(badLimit.status).toBe(400);
    });

    it("filters vehicles by bbox before slicing to limit, sets totalInView & Cache-Control, and sanitizes locationLabel", async () => {
      const nowSecs = Math.floor(Date.now() / 1000);
      const feedBytes = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
        header: { gtfsRealtimeVersion: "2.0" },
        entity: [
          {
            id: "v-outside",
            vehicle: {
              trip: { tripId: "trip-out", routeId: "WST_1" },
              position: { latitude: -33.50, longitude: 151.30 },
              timestamp: nowSecs,
              stopId: ".ES0.90 Loc",
              vehicle: { id: "v-out", label: "Unit 5075" },
            },
          },
          {
            id: "v-inside-1",
            vehicle: {
              trip: { tripId: "trip-in-1", routeId: "NSN_1" },
              position: { latitude: -33.88, longitude: 151.20 },
              timestamp: nowSecs - 5,
              stopId: "Hornsby.HY66 Loc",
              vehicle: { id: "v-in-1", label: "Waratah" },
            },
          },
          {
            id: "v-inside-2",
            vehicle: {
              trip: { tripId: "trip-in-2", routeId: "IWL_1" },
              position: { latitude: -33.89, longitude: 151.19 },
              timestamp: nowSecs - 10,
              stopId: "Mountains.MT12",
              vehicle: { id: "v-in-2", label: "Unit 4012" },
            },
          },
        ],
      }).finish();

      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        arrayBuffer: async () => feedBytes,
      } as unknown as Response);

      const res = await vehiclesGet(
        new Request(
          "http://localhost/api/mobile/vehicles?mode=train&minLat=-33.95&maxLat=-33.80&minLon=151.10&maxLon=151.25&limit=1",
        ),
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("Cache-Control")).toBe("public, max-age=10, s-maxage=15, stale-while-revalidate=30");

      const data = await res.json();
      expect(data.totalInView).toBe(2);
      expect(data.vehicles).toHaveLength(1);
      expect(data.vehicles[0].tripId).toBe("trip-in-1");
      expect(data.vehicles[0].locationLabel).toBe("Near Hornsby");

      // tripId requests bypass bbox clipping and use no-store
      const tripRes = await vehiclesGet(
        new Request("http://localhost/api/mobile/vehicles?mode=train&tripId=trip-out"),
      );
      expect(tripRes.status).toBe(200);
      expect(tripRes.headers.get("Cache-Control")).toBe("no-store");
      const tripData = await tripRes.json();
      expect(tripData.vehicles).toHaveLength(1);
      expect(tripData.vehicles[0].locationLabel).toBeUndefined();
      expect(tripData.vehicles[0].label).toBeUndefined();
    });

    it("derives clean locationLabel and rejects raw internal tokens", () => {
      expect(deriveVehicleLocationLabel(".ES0.90 Loc")).toBeUndefined();
      expect(deriveVehicleLocationLabel("Unit 5075")).toBeUndefined();
      expect(deriveVehicleLocationLabel("200060")).toBeUndefined();
      expect(deriveVehicleLocationLabel("Hornsby.HBY Car Sdgs Exit Loc")).toBe("Near Hornsby");
      expect(deriveVehicleLocationLabel("MetroNet.304")).toBe("Metro network");
      expect(deriveVehicleLocationLabel("Mountains.K1")).toBe("Blue Mountains");
    });

    it("sanitizes boardingPlatform and journey stop/line/destination text", () => {
      expect(
        boardingPlatform({
          name: "Central Station, Platform 18, Sydney",
          properties: { platformName: "Platform 18", platform: "LRA1" },
        }),
      ).toBe("18");
      expect(
        boardingPlatform({
          name: "Central Station",
          properties: { platformName: "Platform 16" },
        }),
      ).toBe("16");
      expect(
        boardingPlatform({
          name: "Central Station",
          properties: { platformName: "Central Station, Elizabeth St, Stand E" },
        }),
      ).toBe("E");
      expect(
        boardingPlatform({
          name: "Manly Wharf",
          properties: { platformName: "Wharf 2" },
        }),
      ).toBe("2");
      expect(
        boardingPlatform({
          name: "Haymarket Light Rail Stop, Rawson Pl",
          properties: { platformName: "Haymarket Light Rail Stop, Rawson Pl" },
          disassembledName: "Haymarket Light Rail Stop, Rawson Pl",
        }),
      ).toBeUndefined();
      expect(
        boardingPlatform({
          name: "Campbell Pde opp Curlewis St",
          properties: { platformName: "Campbell Pde opp Curlewis St" },
          disassembledName: "Campbell Pde opp Curlewis St",
        }),
      ).toBeUndefined();
      expect(
        boardingPlatform({
          name: "Manly Wharf Hotel, East Esplanade",
          disassembledName: "Manly Wharf Hotel, East Esplanade",
        }),
      ).toBeUndefined();
      expect(
        boardingPlatform({
          name: "Circular Quay, Wharf 3, Sydney",
        }),
      ).toBe("3");
      expect(
        boardingPlatform({
          name: "Sydney Stop",
          properties: { platform: "SD07" },
          disassembledName: "LRA1",
        }),
      ).toBeUndefined();
      expect(
        boardingPlatform({
          name: "Campbell Pde opp Curlewis St, Bondi Beach",
          properties: { platformName: "X1", platform: "X1" },
          disassembledName: "X1",
        }),
      ).toBeUndefined();

      const journey = normalizeTripJourney(
        {
          legs: [
            {
              origin: {
                id: "10101100",
                name: "Central Station, Platform 18",
                departureTimePlanned: new Date(Date.now() + 60_000).toISOString(),
                properties: { platformName: "18" },
              },
              destination: {
                id: "10101101",
                name: "Town Hall Station, Unit 5075",
                arrivalTimePlanned: new Date(Date.now() + 300_000).toISOString(),
              },
              transportation: {
                number: "T1",
                product: { class: 1 },
                destination: { name: "Hornsby .ES0.90 Loc" },
              },
            },
          ],
        },
        "sydneytrains",
      );

      expect(journey).not.toBeNull();
      expect(journey?.platform).toBe("18");
      expect(journey?.destination).toBe("Town Hall Station");
    });
  });

  describe("Alerts HTML Decoding & Error Handling", () => {
    it("decodes named and numeric HTML entities cleanly", () => {
      expect(stripHtml("<p>Trains aren&rsquo;t stopping &ndash; check &ldquo;Plan&rdquo;&#8230; &#x2014; ok</p>")).toBe(
        "Trains aren\u2019t stopping \u2013 check \u201CPlan\u201D\u2026 \u2014 ok",
      );
    });

    it("returns 503 when TFNSW_API_KEY is missing or upstream fails with no cache", async () => {
      delete process.env.TFNSW_API_KEY;
      const missingKeyRes = await alertsGet(new Request("http://localhost/api/mobile/alerts"));
      expect(missingKeyRes.status).toBe(503);

      process.env.TFNSW_API_KEY = "test-valid-tfnsw-key";
      global.fetch = vi.fn().mockResolvedValue({ ok: false, status: 500 } as unknown as Response);
      const upstreamFailRes = await alertsGet(new Request("http://localhost/api/mobile/alerts"));
      expect(upstreamFailRes.status).toBe(503);
    });
  });

  describe("Stop Finder & Trip Route Hardening", () => {
    it("stop-finder passes EPSG:4326, hoists assignedStops modes, and returns 503 on upstream failure", async () => {
      let capturedUrl = "";
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        capturedUrl = input.toString();
        return {
          ok: true,
          json: async () => ({
            locations: [
              {
                id: "2000480",
                name: "Victoria Cross Station",
                type: "stop",
                coord: [-33.8375, 151.2073],
                assignedStops: [{ id: "2000480", name: "Victoria Cross", type: "stop", modes: [2, 5] }],
              },
            ],
          }),
        } as unknown as Response;
      });

      const okRes = await stopFinderGet(new NextRequest("http://localhost/api/stop-finder?query=Victoria+Cross"));
      expect(okRes.status).toBe(200);
      expect(new URL(capturedUrl).searchParams.get("coordOutputFormat")).toBe("EPSG:4326");
      const okJson = await okRes.json();
      expect(okJson.locations[0].modes).toEqual([2, 5]);
      expect(okJson.locations[0].productClasses).toEqual([2, 5]);

      // Upstream error with API key configured must return 503 instead of mock fallback
      global.fetch = vi.fn().mockResolvedValue({ ok: false, status: 502 } as unknown as Response);
      const failRes = await stopFinderGet(new NextRequest("http://localhost/api/stop-finder?query=Central"));
      expect(failRes.status).toBe(503);

      // Mock fallback strictly when key is missing
      delete process.env.TFNSW_API_KEY;
      const mockRes = await stopFinderGet(new NextRequest("http://localhost/api/stop-finder?query=Central"));
      expect(mockRes.status).toBe(200);
      expect(mockRes.headers.get("X-TrackAhead-Mode")).toBe("mock");
    });

    it("trip route guards NaN timeOffset, checks tripResponse.ok, passes EPSG:4326, and guards invalid planned dates", async () => {
      let tripUrl = "";
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        const urlStr = input.toString();
        if (urlStr.includes("/v1/tp/trip")) {
          tripUrl = urlStr;
          return {
            ok: true,
            json: async () => ({
              journeys: [
                {
                  legs: [
                    {
                      origin: { id: "10101100", name: "Central Station" }, // missing departureTimePlanned
                      destination: { id: "10101101", name: "Town Hall Station" },
                      transportation: {
                        product: { class: 1 },
                        properties: { RealtimeTripId: "RT1" },
                      },
                    },
                  ],
                },
              ],
            }),
          } as unknown as Response;
        }
        if (urlStr.includes("/gtfs/realtime/")) {
          const payload = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
            header: { gtfsRealtimeVersion: "2.0" },
            entity: [
              {
                id: "tu1",
                tripUpdate: {
                  trip: { tripId: "RT1" },
                  stopTimeUpdate: [{ stopId: "10101100", departure: { delay: 120 } }],
                },
              },
            ],
          }).finish();
          return { ok: true, arrayBuffer: async () => payload } as unknown as Response;
        }
        return { ok: false } as unknown as Response;
      });

      const res = await tripGet(
        new NextRequest("http://localhost/api/trip?originId=10101100&destinationId=10101101&timeOffset=notanumber"),
      );
      expect(res.status).toBe(200);
      expect(new URL(tripUrl).searchParams.get("coordOutputFormat")).toBe("EPSG:4326");

      // Upstream non-OK trip response returns 503 instead of crashing on .json()
      global.fetch = vi.fn().mockResolvedValue({ ok: false, status: 504 } as unknown as Response);
      const failRes = await tripGet(
        new NextRequest("http://localhost/api/trip?originId=10101100&destinationId=10101101"),
      );
      expect(failRes.status).toBe(503);
    });

    it("trip route rejects extreme/overflow timeOffset values with 400 JSON instead of 500", async () => {
      const fetchMock = vi.fn();
      global.fetch = fetchMock;

      const posRes = await tripGet(
        new NextRequest("http://localhost/api/trip?originId=200060&destinationId=200070&timeOffset=999999999999"),
      );
      expect(posRes.status).toBe(400);
      await expect(posRes.json()).resolves.toMatchObject({ error: expect.any(String) });

      const negRes = await tripGet(
        new NextRequest("http://localhost/api/trip?originId=200060&destinationId=200070&timeOffset=-999999999999"),
      );
      expect(negRes.status).toBe(400);
      await expect(negRes.json()).resolves.toMatchObject({ error: expect.any(String) });

      expect(fetchMock).not.toHaveBeenCalled();
    });

    it("ignores null/empty coord entries in stopFrom and strips internal tokens case-insensitively", () => {
      const journey = normalizeTripJourney(
        {
          legs: [
            {
              origin: {
                id: "10101100",
                name: "Central Station LOC",
                coord: [null, null],
                departureTimePlanned: new Date(Date.now() + 60_000).toISOString(),
              },
              destination: {
                id: "10101101",
                name: "Town Hall Station dist",
                coord: ["", ""],
                arrivalTimePlanned: new Date(Date.now() + 300_000).toISOString(),
              },
              transportation: {
                number: "T1",
                product: { class: 1 },
                destination: { name: "Hornsby sdgs" },
              },
            },
          ],
        },
        "sydneytrains",
      );

      expect(journey).not.toBeNull();
      expect(journey?.calls[0]?.stop.name).toBe("Central Station");
      expect(journey?.calls[0]?.stop.lat).toBeUndefined();
      expect(journey?.calls[0]?.stop.lon).toBeUndefined();
      expect(journey?.calls[1]?.stop.name).toBe("Town Hall Station");
      expect(journey?.calls[1]?.stop.lat).toBeUndefined();
      expect(journey?.calls[1]?.stop.lon).toBeUndefined();
    });
  });

  describe("H3: GTFS-RT Cancellations, Skipped Stops & Departures Trip Updates", () => {
    it("recognizes numeric CANCELED (3), DELETED (4), preserves existing Cancelled, and handles SKIPPED stops", async () => {
      const futureIso1 = new Date(Date.now() + 10 * 60_000).toISOString();
      const futureIso2 = new Date(Date.now() + 15 * 60_000).toISOString();
      const futureIso3 = new Date(Date.now() + 20 * 60_000).toISOString();

      const feedBytes = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
        header: { gtfsRealtimeVersion: "2.0" },
        entity: [
          {
            id: "tu-canceled",
            tripUpdate: {
              trip: { tripId: "trip-canceled-3", scheduleRelationship: 3 }, // CANCELED
            },
          },
          {
            id: "tu-deleted",
            tripUpdate: {
              trip: {
                tripId: "trip-deleted-4",
                scheduleRelationship:
                  4 as unknown as GtfsRealtimeBindings.transit_realtime.TripDescriptor.ScheduleRelationship,
              }, // DELETED (legacy 4)
            },
          },
          {
            id: "tu-deleted-7",
            tripUpdate: {
              trip: { tripId: "trip-deleted-7", scheduleRelationship: 7 }, // DELETED (proto 7)
            },
          },
          {
            id: "tu-already-cancelled",
            tripUpdate: {
              trip: { tripId: "trip-already-cancelled", scheduleRelationship: 0 }, // SCHEDULED
              stopTimeUpdate: [{ stopId: "101", departure: { delay: 60 } }],
            },
          },
          {
            id: "tu-skip-mid",
            tripUpdate: {
              trip: { tripId: "trip-skip-mid", scheduleRelationship: 0 },
              stopTimeUpdate: [
                { stopId: "102", scheduleRelationship: 1 }, // SKIPPED intermediate
                { stopId: "103", departure: { delay: 120 } },
              ],
            },
          },
          {
            id: "tu-skip-boarding",
            tripUpdate: {
              trip: { tripId: "trip-skip-boarding", scheduleRelationship: 0 },
              stopTimeUpdate: [{ stopId: "101", scheduleRelationship: 1 }], // SKIPPED boarding stop
            },
          },
        ],
      }).finish();

      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        arrayBuffer: async () => feedBytes,
      } as unknown as Response);

      const baseCalls = [
        { stop: { id: "101", name: "Stop A" }, time: futureIso1, line: "T1" },
        { stop: { id: "102", name: "Stop B" }, time: futureIso2, line: "T1" },
        { stop: { id: "103", name: "Stop C" }, time: futureIso3, line: "T1" },
      ];

      const updated = await applyExactTripUpdates([
        { id: "trip-canceled-3", line: "T1", destination: "Stop C", mode: "train", source: "sydneytrains", status: "Scheduled", departure: futureIso1, calls: baseCalls },
        { id: "trip-deleted-4", line: "T1", destination: "Stop C", mode: "train", source: "sydneytrains", status: "Scheduled", departure: futureIso1, calls: baseCalls },
        { id: "trip-deleted-7", line: "T1", destination: "Stop C", mode: "train", source: "sydneytrains", status: "Scheduled", departure: futureIso1, calls: baseCalls },
        { id: "trip-already-cancelled", line: "T1", destination: "Stop C", mode: "train", source: "sydneytrains", status: "Cancelled", departure: futureIso1, calls: baseCalls },
        { id: "trip-skip-mid", line: "T1", destination: "Stop C", mode: "train", source: "sydneytrains", status: "Scheduled", departure: futureIso1, calls: baseCalls },
        { id: "trip-skip-boarding", line: "T1", destination: "Stop C", mode: "train", source: "sydneytrains", status: "Scheduled", departure: futureIso1, calls: baseCalls },
      ]);

      expect(updated[0].status).toBe("Cancelled");
      expect(updated[1].status).toBe("Cancelled");
      expect(updated[2].status).toBe("Cancelled");
      expect(updated[3].status).toBe("Cancelled"); // never overwritten with Live
      expect(updated[4].status).toBe("Live");
      expect(updated[4].calls.map((c) => c.stop.id)).toEqual(["101", "103"]);
      expect(Date.parse(updated[4].calls[1].time!)).toBe(Date.parse(futureIso3) + 120_000);
      expect(updated[5].status).toBe("Cancelled");
    });

    it("applies exact GTFS-RT trip updates inside /api/mobile/departures", async () => {
      const futureIso = new Date(Date.now() + 10 * 60_000).toISOString();
      const rtBytes = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
        header: { gtfsRealtimeVersion: "2.0" },
        entity: [
          {
            id: "dep-cancel",
            tripUpdate: {
              trip: { tripId: "RT-DEP-1", scheduleRelationship: 3 },
            },
          },
        ],
      }).finish();

      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        const url = input.toString();
        if (url.includes("/v1/tp/departure_mon")) {
          return {
            ok: true,
            json: async () => ({
              locations: [{ id: "200060", name: "Central Station", modes: [1] }],
              stopEvents: [
                {
                  location: { id: "200060", name: "Central Station", coord: [-33.883, 151.206] },
                  departureTimePlanned: futureIso,
                  departureTimeEstimated: futureIso,
                  transportation: {
                    number: "T1",
                    product: { class: 1 },
                    destination: { id: "215010", name: "Parramatta Station" },
                    properties: { RealtimeTripId: "RT-DEP-1" },
                  },
                },
              ],
            }),
          } as unknown as Response;
        }
        if (url.includes("/v2/gtfs/realtime/sydneytrains")) {
          return { ok: true, arrayBuffer: async () => rtBytes } as unknown as Response;
        }
        return { ok: false, status: 404 } as unknown as Response;
      });

      const res = await departuresGet(new Request("http://localhost/api/mobile/departures?station=200060"));
      expect(res.status).toBe(200);
      const body = await res.json();
      expect(body.journeys).toHaveLength(1);
      expect(body.journeys[0].status).toBe("Cancelled");
    });
  });

  describe("H4, A1 & L3: Timetable Paging, Completeness & Platform ID Preservation", () => {
    it("validates time param, filters to requested Sydney date, computes completeness/nextTime, and preserves child platform ID", async () => {
      const badTime = await timetableGet(
        new Request("http://localhost/api/mobile/timetable?station=200060&date=2027-01-05&time=25:99"),
      );
      expect(badTime.status).toBe(400);

      // 83 rows on date -> completeness="complete", nextTime=null, and child platform ID 2162201 preserved over parent 216210
      let capturedUrl = "";
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        capturedUrl = input.toString();
        return {
          ok: true,
          json: async () => ({
            locations: [{ id: "216210", name: "Sefton Station", modes: [1] }],
            stopEvents: Array.from({ length: 83 }, (_, idx) => {
              const totalMin = 14 * 60 + idx * 10;
              const hh = String(Math.floor(totalMin / 60) % 24).padStart(2, "0");
              const mm = String(totalMin % 60).padStart(2, "0");
              const isNextDay = totalMin >= 24 * 60;
              const day = isNextDay ? "06" : "05";
              return {
                location: { id: "2162201", name: "Sefton Station, Platform 1" },
                departureTimePlanned: `2027-01-${day}T${hh}:${mm}:00+11:00`,
                transportation: {
                  number: "T3",
                  product: { class: 1 },
                  destination: { name: "Central Station" },
                  properties: { RealtimeTripId: `SEF-${idx}` },
                },
              };
            }),
          }),
        } as unknown as Response;
      });

      const smallRes = await timetableGet(
        new Request("http://localhost/api/mobile/timetable?station=2162201&date=2027-01-05&time=14:00"),
      );
      expect(smallRes.status).toBe(200);
      expect(new URL(capturedUrl).searchParams.get("itdTime")).toBe("1400");
      const smallBody = await smallRes.json();
      expect(smallBody.station.id).toBe("2162201");
      expect(smallBody.requestedTime).toBe("14:00");
      expect(smallBody.completeness).toBe("complete");
      expect(smallBody.nextTime).toBeNull();
      expect(smallBody.journeys.length).toBeLessThan(83); // next-day rows filtered out

      // 150 rows all on requested Sydney date -> completeness="capped" and nextTime set
      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({
          locations: [{ id: "200060", name: "Central Station", modes: [1] }],
          stopEvents: Array.from({ length: 150 }, (_, idx) => {
            const totalMin = 14 * 60 + idx;
            const hh = String(Math.floor(totalMin / 60)).padStart(2, "0");
            const mm = String(totalMin % 60).padStart(2, "0");
            return {
              location: { id: "200060", name: "Central Station" },
              departureTimePlanned: `2027-01-05T${hh}:${mm}:00+11:00`,
              transportation: {
                number: "T1",
                product: { class: 1 },
                destination: { name: "Hornsby" },
                properties: { RealtimeTripId: `CEN-${idx}` },
              },
            };
          }),
        }),
      } as unknown as Response);

      const cappedRes = await timetableGet(
        new Request("http://localhost/api/mobile/timetable?station=200060&date=2027-01-05&time=14:00"),
      );
      expect(cappedRes.status).toBe(200);
      const cappedBody = await cappedRes.json();
      expect(cappedBody.completeness).toBe("capped");
      expect(cappedBody.nextTime).toBe("16:29");
      expect(cappedBody.journeys).toHaveLength(150);

      // 150 rows where the 150th row has already crossed into the next Sydney date -> complete
      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({
          locations: [{ id: "200060", name: "Central Station", modes: [1] }],
          stopEvents: Array.from({ length: 150 }, (_, idx) => {
            const totalMin = 22 * 60 + idx;
            const hh = String(Math.floor(totalMin / 60) % 24).padStart(2, "0");
            const mm = String(totalMin % 60).padStart(2, "0");
            const day = totalMin >= 24 * 60 ? "06" : "05";
            return {
              location: { id: "200060", name: "Central Station" },
              departureTimePlanned: `2027-01-${day}T${hh}:${mm}:00+11:00`,
              transportation: {
                number: "T1",
                product: { class: 1 },
                destination: { name: "Hornsby" },
                properties: { RealtimeTripId: `CEN-NEXT-${idx}` },
              },
            };
          }),
        }),
      } as unknown as Response);

      const spilloverRes = await timetableGet(
        new Request("http://localhost/api/mobile/timetable?station=200060&date=2027-01-05&time=22:00"),
      );
      const spilloverBody = await spilloverRes.json();
      expect(spilloverBody.completeness).toBe("complete");
      expect(spilloverBody.nextTime).toBeNull();
    });
  });

  describe("H6 & M14: Per-leg Tracking Metadata & GTFS startDate", () => {
    it("emits tripId, source, serviceDate on each transit leg and propagates GTFS startDate & leg 2 cancellation", async () => {
      const leg1Dep = "2027-01-02T00:10:00+11:00";
      const leg1Arr = "2027-01-02T00:20:00+11:00";
      const leg2Dep = "2027-01-02T00:25:00+11:00";
      const leg2Arr = "2027-01-02T00:45:00+11:00";

      const journey = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "2162201", name: "Sefton Station", coord: [-33.884, 150.999], departureTimePlanned: leg1Dep },
              destination: { id: "2141101", name: "Lidcombe Station", coord: [-33.864, 151.045], arrivalTimePlanned: leg1Arr },
              transportation: { number: "T3", product: { class: 1 }, properties: { RealtimeTripId: "LEG1-T3" } },
            },
            {
              origin: { id: "2141102", name: "Lidcombe Station", coord: [-33.864, 151.045], departureTimePlanned: leg2Dep },
              destination: { id: "200060", name: "Central Station", coord: [-33.883, 151.206], arrivalTimePlanned: leg2Arr },
              transportation: { number: "T1", product: { class: 1 }, properties: { RealtimeTripId: "LEG2-T1" } },
            },
          ],
        },
        undefined,
      );

      expect(journey).not.toBeNull();
      expect(journey?.legs).toHaveLength(2);
      expect(journey?.legs?.[0]).toMatchObject({ tripId: "LEG1-T3", source: "sydneytrains", serviceDate: "2027-01-02" });
      expect(journey?.legs?.[1]).toMatchObject({ tripId: "LEG2-T1", source: "sydneytrains", serviceDate: "2027-01-02" });

      // GTFS-RT updates leg 1 startDate to 20270101 (past-midnight run) and cancels leg 2
      const rtBytes = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
        header: { gtfsRealtimeVersion: "2.0" },
        entity: [
          {
            id: "u1",
            tripUpdate: {
              trip: { tripId: "LEG1-T3", startDate: "20270101", scheduleRelationship: 0 },
            },
          },
          {
            id: "u2",
            tripUpdate: {
              trip: { tripId: "LEG2-T1", startDate: "20270101", scheduleRelationship: 3 },
            },
          },
        ],
      }).finish();

      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        arrayBuffer: async () => rtBytes,
      } as unknown as Response);

      const updated = await applyExactTripUpdates([journey!]);
      expect(updated[0].serviceDate).toBe("2027-01-01");
      expect(updated[0].legs?.[0].serviceDate).toBe("2027-01-01");
      expect(updated[0].legs?.[1].serviceDate).toBe("2027-01-01");
      expect(updated[0].status).toBe("Cancelled");
    });
  });

  describe("H7, M27, L1: Opal Fares, Airport Access Fee & Intermodal Transfer", () => {
    it("applies Station Access Fee for Domestic Airport entry/exit but NOT pass-through trains", () => {
      const tapTime = "2027-01-13T12:00:00+11:00"; // Wed off-peak

      const toAirport = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "200060", name: "Central Station", coord: [-33.883, 151.206], departureTimePlanned: tapTime },
              destination: { id: "202020", name: "Domestic Airport Station", coord: [-33.933, 151.187], arrivalTimePlanned: "2027-01-13T12:12:00+11:00" },
              transportation: { number: "T8", product: { class: 1 } },
            },
          ],
        },
        "sydneytrains",
      );
      expect(toAirport?.fare).toBeCloseTo(3.03 + 17.92, 2);

      const passThrough = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "200060", name: "Central Station", coord: [-33.883, 151.206], departureTimePlanned: tapTime },
              stopSequence: [
                { id: "202020", name: "Domestic Airport Station", coord: [-33.933, 151.187], departureTimePlanned: "2027-01-13T12:12:00+11:00" },
              ],
              destination: { id: "221210", name: "Revesby Station", coord: [-33.952, 151.015], arrivalTimePlanned: "2027-01-13T12:35:00+11:00" },
              transportation: { number: "T8", product: { class: 1 } },
            },
          ],
        },
        "sydneytrains",
      );
      expect(passThrough?.fare).toBeLessThan(10);
    });

    it("prices mixed-mode Train + Ferry trips across both modes with $2 intermodal discount and omits fare for unknown modes", () => {
      const tapTime = "2027-01-13T12:00:00+11:00"; // Wed off-peak
      const mixed = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "213110", name: "Ashfield Station", coord: [-33.887, 151.125], departureTimePlanned: tapTime },
              destination: { id: "200020", name: "Circular Quay Station", coord: [-33.861, 151.211], arrivalTimePlanned: "2027-01-13T12:20:00+11:00" },
              transportation: { number: "T2", product: { class: 1 } },
            },
            {
              origin: { id: "200020", name: "Circular Quay Wharf", coord: [-33.861, 151.211], departureTimePlanned: "2027-01-13T12:30:00+11:00" },
              destination: { id: "209573", name: "Manly Wharf", coord: [-33.800, 151.284], arrivalTimePlanned: "2027-01-13T13:00:00+11:00" },
              transportation: { number: "F1", product: { class: 9 } },
            },
          ],
        },
        undefined,
      );

      // Train Band 1 off-peak ($3.03) + Ferry Band 2 off-peak ($6.23 - $2.00 = $4.23) = $7.26
      expect(mixed?.fare).toBeCloseTo(7.26, 2);

      const unknownMode = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "1", name: "Stop A", departureTimePlanned: tapTime },
              destination: { id: "2", name: "Stop B", arrivalTimePlanned: "2027-01-13T12:30:00+11:00" },
              transportation: { number: "Special", product: { class: 100, name: "Charter" } },
            },
          ],
        },
        undefined,
      );
      expect(unknownMode?.fare).toBeUndefined();
    });

    it("applies NSW Australia Day off-peak and Blue Mountains 06:15 AM peak inside normalizeTripJourney", () => {
      const australiaDay = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "200060", name: "Central Station", coord: [-33.883, 151.206], departureTimePlanned: "2027-01-26T08:00:00+11:00" },
              destination: { id: "215010", name: "Parramatta Station", coord: [-33.817, 151.005], arrivalTimePlanned: "2027-01-26T08:30:00+11:00" },
              transportation: { number: "T1", product: { class: 1 } },
            },
          ],
        },
        "sydneytrains",
      );
      expect(australiaDay?.isPeak).toBe(false);
      expect(australiaDay?.fare).toBe(4.34);

      const bmtEarly = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "200060", name: "Central Station", coord: [-33.883, 151.206], departureTimePlanned: "2027-01-13T06:15:00+11:00" },
              destination: { id: "278010", name: "Katoomba Station", coord: [-33.713, 150.311], arrivalTimePlanned: "2027-01-13T08:15:00+11:00" },
              transportation: { number: "Blue Mountains Line", product: { class: 1 } },
            },
          ],
        },
        "sydneytrains",
      );
      expect(bmtEarly?.isPeak).toBe(true);
      expect(bmtEarly?.fare).toBe(10.66);
    });
  });

  describe("M2 & M13: Passing Stops Filtered & destinationStopId Included", () => {
    it("omits timeless passing stops from calls while keeping path fallback and Call.mode", () => {
      const journey = normalizeTripJourney(
        {
          legs: [
            {
              origin: { id: "213110", name: "Ashfield Station", coord: [-33.887, 151.125], departureTimePlanned: "2027-01-13T10:00:00+11:00" },
              stopSequence: [
                { id: "213010", name: "Summer Hill Station", coord: [-33.891, 151.138] }, // no time -> passing
                { id: "204910", name: "Petersham Station", coord: [-33.894, 151.155] },  // no time -> passing
              ],
              destination: { id: "201610", name: "Redfern Station", coord: [-33.892, 151.199], arrivalTimePlanned: "2027-01-13T10:09:00+11:00" },
              transportation: { number: "T2", product: { class: 1 } },
            },
          ],
        },
        "sydneytrains",
      );

      expect(journey?.calls.map((c) => c.stop.name)).toEqual(["Ashfield Station", "Redfern Station"]);
      expect(journey?.calls[0].mode).toBe("train");
      expect(journey?.path?.length).toBe(4); // origin + 2 passing stop coords + destination preserved
    });

    it("includes valid destinationStopId in /departures and strips suburbID/streetID/poiID", async () => {
      const futureIso = new Date(Date.now() + 10 * 60_000).toISOString();
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        if (input.toString().includes("/gtfs/")) {
          return { ok: false, status: 404 } as unknown as Response;
        }
        return {
          ok: true,
          json: async () => ({
            locations: [{ id: "200060", name: "Central Station", modes: [5] }],
            stopEvents: [
              {
                location: { id: "200060", name: "Central Station" },
                departureTimePlanned: futureIso,
                transportation: {
                  number: "438X",
                  product: { class: 5 },
                  destination: { id: "204610", name: "Abbotsford Wharf" },
                },
              },
              {
                location: { id: "200060", name: "Central Station" },
                departureTimePlanned: futureIso,
                transportation: {
                  number: "333",
                  product: { class: 5 },
                  destination: { id: "suburbID:1234", name: "Bondi Beach" },
                },
              },
            ],
          }),
        } as unknown as Response;
      });

      const res = await departuresGet(new Request("http://localhost/api/mobile/departures?station=200060"));
      expect(res.status).toBe(200);
      const body = await res.json();
      expect(body.journeys[0].destinationStopId).toBe("204610");
      expect(body.journeys[1].destinationStopId).toBeUndefined();
    });
  });

  describe("M19 & M20: Balanced Multi-Mode Vehicle Quotas, Spatial Spread & unavailableFeeds", () => {
    it("allocates per-mode quotas and spatial grid spread for All-mode queries", async () => {
      const nowSecs = Math.floor(Date.now() / 1000);
      const makeFeed = (count: number, prefix: string, baseLat: number, baseLon: number, spread = false) =>
        GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
          header: { gtfsRealtimeVersion: "2.0" },
          entity: Array.from({ length: count }, (_, idx) => ({
            id: `${prefix}-${idx}`,
            vehicle: {
              trip: { tripId: `${prefix}-trip-${idx}` },
              position: {
                latitude: baseLat + (spread ? (idx % 5) * 0.05 : idx * 0.0001),
                longitude: baseLon + (spread ? Math.floor(idx / 5) * 0.05 : idx * 0.0001),
              },
              timestamp: nowSecs - (prefix === "bus" ? idx : idx + 20),
              vehicle: { id: `${prefix}-veh-${idx}` },
            },
          })),
        }).finish();

      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        const url = input.toString();
        if (url.includes("/buses")) return { ok: true, arrayBuffer: async () => makeFeed(150, "bus", -33.88, 151.20, true) } as unknown as Response;
        if (url.includes("/sydneytrains")) return { ok: true, arrayBuffer: async () => makeFeed(20, "train", -33.85, 151.10, true) } as unknown as Response;
        if (url.includes("/metro")) return { ok: true, arrayBuffer: async () => makeFeed(5, "metro", -33.87, 151.20) } as unknown as Response;
        if (url.includes("/sydneyferries")) return { ok: true, arrayBuffer: async () => makeFeed(5, "ferry", -33.85, 151.22) } as unknown as Response;
        if (url.includes("/lightrail/cbdandsoutheast")) return { ok: true, arrayBuffer: async () => makeFeed(5, "lr", -33.88, 151.21) } as unknown as Response;
        return { ok: true, arrayBuffer: async () => makeFeed(0, "empty", -33.88, 151.21) } as unknown as Response;
      });

      const res = await vehiclesGet(new Request("http://localhost/api/mobile/vehicles?limit=50"));
      expect(res.status).toBe(200);
      const data = await res.json();
      expect(data.vehicles).toHaveLength(50);

      const counts = data.vehicles.reduce((acc: Record<string, number>, v: { mode: string }) => {
        acc[v.mode] = (acc[v.mode] ?? 0) + 1;
        return acc;
      }, {});
      expect(counts.train).toBeGreaterThanOrEqual(17);
      expect(counts.metro).toBe(5);
      expect(counts.ferry).toBe(5);
      expect(counts.lightRail).toBe(5);
      expect(counts.bus).toBeGreaterThanOrEqual(10);
    });

    it("tries v2 fallback for lightrail_iw on 404 and reports unavailableFeeds when still failing", async () => {
      const nowSecs = Math.floor(Date.now() / 1000);
      const cbdBytes = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
        header: { gtfsRealtimeVersion: "2.0" },
        entity: [
          {
            id: "cbd-1",
            vehicle: {
              trip: { tripId: "cbd-trip-1", routeId: "L2" },
              position: { latitude: -33.88, longitude: 151.21 },
              timestamp: nowSecs,
              vehicle: { id: "cbd-v1" },
            },
          },
        ],
      }).finish();
      const emptyBytes = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
        header: { gtfsRealtimeVersion: "2.0" },
        entity: [],
      }).finish();

      const warnSpy = vi.spyOn(console, "warn").mockImplementation(() => {});
      const calledUrls: string[] = [];
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        const url = input.toString();
        calledUrls.push(url);
        if (url.includes("/lightrail/innerwest")) {
          return { ok: false, status: 404 } as unknown as Response;
        }
        if (url.includes("/lightrail/cbdandsoutheast")) {
          return { ok: true, arrayBuffer: async () => cbdBytes } as unknown as Response;
        }
        return { ok: true, arrayBuffer: async () => emptyBytes } as unknown as Response;
      });

      const res = await vehiclesGet(new Request("http://localhost/api/mobile/vehicles?mode=lightRail"));
      expect(res.status).toBe(200);
      const body = await res.json();
      expect(body.unavailableFeeds).toContain("lightrail_iw");
      expect(body.vehicles).toHaveLength(1);
      expect(calledUrls.some((u) => u.includes("/v1/gtfs/vehiclepos/lightrail/innerwest"))).toBe(true);
      expect(calledUrls.some((u) => u.includes("/v2/gtfs/vehiclepos/lightrail/innerwest"))).toBe(true);
      expect(warnSpy).toHaveBeenCalled();
    });
  });

  describe("M28 & M29: Departures Mode Filter & Alerts Priority Ranking", () => {
    it("passes exclMOT_* and limit=100 on /api/mobile/departures?mode=metro", async () => {
      let capturedUrl = "";
      global.fetch = vi.fn().mockImplementation(async (input: RequestInfo | URL) => {
        capturedUrl = input.toString();
        return {
          ok: true,
          json: async () => ({
            locations: [{ id: "200060", name: "Central Station", modes: [2] }],
            stopEvents: [],
          }),
        } as unknown as Response;
      });

      const res = await departuresGet(new Request("http://localhost/api/mobile/departures?station=200060&mode=metro"));
      expect(res.status).toBe(200);
      const params = new URL(capturedUrl).searchParams;
      expect(params.get("limit")).toBe("100");
      expect(params.get("excludedMeans")).toBe("checkbox");
      expect(params.get("exclMOT_1")).toBe("1");
      expect(params.get("exclMOT_2")).toBeNull();
      expect(params.get("exclMOT_5")).toBe("1");
    });

    it("ranks canonical full-name T1 alert above 60 coach alerts and returns up to 100 alerts", async () => {
      const coachAlerts = Array.from({ length: 60 }, (_, idx) => ({
        id: `coach-${idx}`,
        title: `Regional Coach Notice ${idx}`,
        priority: "high",
        affected: { lines: [{ number: `7${idx}` }] },
      }));
      const t1Alert = {
        id: "t1-trackwork",
        title: "Buses replace trains between North Sydney and Wynyard",
        priority: "normal",
        affected: { lines: [{ number: "T1 North Shore & Western Line" }] },
      };

      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({ infos: { current: [...coachAlerts, t1Alert] } }),
      } as unknown as Response);

      const res = await alertsGet(new Request("http://localhost/api/mobile/alerts"));
      expect(res.status).toBe(200);
      const body = await res.json();
      expect(body.alerts).toHaveLength(61);
      expect(body.alerts[0].id).toBe("t1-trackwork");

      const filtered = await alertsGet(new Request("http://localhost/api/mobile/alerts?line=T1"));
      const filteredBody = await filtered.json();
      expect(filteredBody.alerts.map((a: { id: string }) => a.id)).toContain("t1-trackwork");
    });
  });

  describe("L9: Stop-finder 5.5s Budget & 404 stop_not_found vs 200 Valid Empty Schedule", () => {
    it("caps stop-finder initial + fallback retries within a single 5500ms budget", async () => {
      vi.useFakeTimers();
      try {
        const start = Date.now();
        let finishedAt = 0;
        let fetchCount = 0;
        global.fetch = vi.fn().mockImplementation((_input: RequestInfo | URL, init?: RequestInit) => {
          fetchCount++;
          if (fetchCount === 1) {
            return Promise.resolve({
              ok: true,
              json: async () => ({ locations: [] }),
            } as unknown as Response);
          }
          // Subsequent fallback retries hang until aborted by the 5500ms budget
          return new Promise((_resolve, reject) => {
            init?.signal?.addEventListener("abort", () => reject(new DOMException("Aborted", "AbortError")));
          });
        });

        const promise = stopFinderGet(new NextRequest("http://localhost/api/stop-finder?query=Coogee+Beach")).then((r) => {
          finishedAt = Date.now();
          return r;
        });
        await vi.advanceTimersByTimeAsync(5600);
        const res = await promise;
        expect(res.status).toBe(200);
        const body = await res.json();
        expect(body.locations).toEqual([]);
        expect(finishedAt - start).toBeLessThanOrEqual(5500);

        // When initial request consumes >= 4800ms (remaining < 800ms), retries are skipped
        fetchCount = 0;
        global.fetch = vi.fn().mockImplementation((_input: RequestInfo | URL, init?: RequestInit) => {
          fetchCount++;
          return new Promise((_resolve, reject) => {
            init?.signal?.addEventListener("abort", () => reject(new DOMException("Aborted", "AbortError")));
          });
        });
        const slowStart = Date.now();
        let slowFinishedAt = 0;
        const slowPromise = stopFinderGet(new NextRequest("http://localhost/api/stop-finder?query=Central")).then((r) => {
          slowFinishedAt = Date.now();
          return r;
        });
        await vi.advanceTimersByTimeAsync(4100);
        const slowRes = await slowPromise;
        expect(slowRes.status).toBe(503);
        expect(fetchCount).toBe(1);
        expect(slowFinishedAt - slowStart).toBeLessThanOrEqual(4100);
      } finally {
        vi.useRealTimers();
      }
    });

    it("returns 404 stop_not_found on invalid stops while preserving 200 on valid empty schedules", async () => {
      // Invalid stop on departures (locations: []) -> 404
      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({ locations: [], stopEvents: [] }),
      } as unknown as Response);
      const dep404 = await departuresGet(new Request("http://localhost/api/mobile/departures?station=notastopzzz"));
      expect(dep404.status).toBe(404);
      expect(dep404.headers.get("Cache-Control")).toBe("no-store");
      await expect(dep404.json()).resolves.toMatchObject({ error: { code: "stop_not_found" } });

      // Invalid stop on timetable (locations: []) -> 404
      const tt404 = await timetableGet(new Request("http://localhost/api/mobile/timetable?station=notastopzzz&date=2027-01-05"));
      expect(tt404.status).toBe(404);

      // Invalid stop on journeys (systemMessages error + journeys: []) -> 404
      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({
          journeys: [],
          systemMessages: [{ type: "error", code: -4000, text: "Invalid origin stop" }],
        }),
      } as unknown as Response);
      const jr404 = await journeysGet(new Request("http://localhost/api/mobile/journeys?from=99999999&to=200060"));
      expect(jr404.status).toBe(404);
      await expect(jr404.json()).resolves.toMatchObject({ error: { code: "stop_not_found" } });

      // Valid stop with empty schedule (locations non-empty, no error systemMessages) -> 200
      global.fetch = vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({
          locations: [{ id: "216210", name: "Sefton Station", modes: [1] }],
          stopEvents: [],
        }),
      } as unknown as Response);
      const dep200 = await departuresGet(new Request("http://localhost/api/mobile/departures?station=216210"));
      expect(dep200.status).toBe(200);
      await expect(dep200.json()).resolves.toEqual({ journeys: [] });
    });
  });

  describe("420-route emulator audit regressions", () => {
    it("retries core locality when stop-finder only returns suburb-suffix matches like Dulwich Grove for Dulwich Hill Light Rail", async () => {
      const fetchMock = vi.fn().mockImplementation((input: string | URL) => {
        const url = String(input);
        if (url.includes("name_sf=Dulwich+Hill+Light+Rail")) {
          return Promise.resolve({
            ok: true,
            json: async () => ({
              locations: [
                {
                  id: "10101622",
                  disassembledName: "Dulwich Grove Light Rail, Dulwich Hill",
                  name: "Dulwich Grove Light Rail, Dulwich Hill, Dulwich Hill",
                  modes: [4, 5],
                },
              ],
            }),
          });
        }
        return Promise.resolve({
          ok: true,
          json: async () => ({
            locations: [
              {
                id: "10101393",
                disassembledName: "Dulwich Hill Station, Dulwich Hill",
                name: "Dulwich Hill Station, Dulwich Hill, Dulwich Hill",
                modes: [2, 4, 5],
              },
              {
                id: "10101622",
                disassembledName: "Dulwich Grove Light Rail, Dulwich Hill",
                name: "Dulwich Grove Light Rail, Dulwich Hill, Dulwich Hill",
                modes: [4, 5],
              },
            ],
          }),
        });
      });
      global.fetch = fetchMock as unknown as typeof fetch;

      const res = await stopFinderGet(
        new NextRequest("http://localhost/api/stop-finder?query=Dulwich+Hill+Light+Rail"),
      );
      expect(res.status).toBe(200);
      const body = (await res.json()) as { locations: Array<{ id: string; disassembledName?: string }> };
      expect(body.locations[0]?.id).toBe("10101393");
    });

    it("falls back to full stop name when disassembledName is only 'Platform 2' and treats class 100 footpaths as walk", () => {
      const airportTrip = normalizeTripJourney(
        {
          legs: [
            {
              transportation: { number: "T8", name: "T8 Airport & South Line", product: { class: 1 } },
              origin: {
                id: "2000343",
                name: "Central Station, Platform 23, Sydney",
                disassembledName: "Central Station, Platform 23",
                departureTimePlanned: "2027-01-02T07:00:00Z",
              },
              stopSequence: [
                {
                  id: "2000343",
                  name: "Central Station, Platform 23, Sydney",
                  disassembledName: "Central Station, Platform 23",
                  departureTimePlanned: "2027-01-02T07:00:00Z",
                },
                {
                  id: "202092",
                  name: "Domestic Airport Station, Platform 2, Mascot",
                  disassembledName: "Platform 2",
                  properties: {
                    STOP_NAME_WITH_PLACE: "Platform 2,",
                    STOP_NAME: "undefined, Platform 2",
                  },
                  arrivalTimePlanned: "2027-01-02T07:09:00Z",
                },
              ],
              destination: {
                id: "202092",
                name: "Domestic Airport Station, Platform 2, Mascot",
                disassembledName: "Platform 2",
                properties: {
                  STOP_NAME_WITH_PLACE: "Platform 2,",
                  STOP_NAME: "undefined, Platform 2",
                },
                arrivalTimePlanned: "2027-01-02T07:09:00Z",
              },
            },
          ],
        },
        "sydneytrains",
      );
      expect(airportTrip?.calls[1]?.stop.name).toBe("Domestic Airport Station, Platform 2, Mascot");

      const footpathOnly = normalizeTripJourney(
        {
          legs: [
            {
              transportation: { name: "Footpath", product: { class: 100, name: "Footpath" } },
              origin: { id: "200050", name: "St James Station, Sydney", departureTimePlanned: "2027-01-02T22:00:00Z" },
              destination: { id: "2000441", name: "Barangaroo Wharf, Barangaroo", arrivalTimePlanned: "2027-01-02T22:21:00Z" },
            },
          ],
        },
        "sydneytrains",
      );
      expect(footpathOnly).toBeNull();
    });
  });
});
