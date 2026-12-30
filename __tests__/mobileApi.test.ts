import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import GtfsRealtimeBindings from "gtfs-realtime-bindings";
import {
  boardingPlatform,
  deriveVehicleLocationLabel,
  normalizeTripJourney,
  resetMobileCachesForTests,
  stripHtml,
} from "../src/app/api/mobile/shared";
import { GET as nearbyGet } from "../src/app/api/mobile/nearby/route";
import { GET as vehiclesGet } from "../src/app/api/mobile/vehicles/route";
import { GET as alertsGet } from "../src/app/api/mobile/alerts/route";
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
      expect(res.headers.get("Cache-Control")).toBe("public, max-age=30, s-maxage=30");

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
      expect(res.headers.get("Cache-Control")).toBe("public, max-age=10, s-maxage=10");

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
});
