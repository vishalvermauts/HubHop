import { describe, it, expect, vi } from 'vitest';
import { GET } from '../src/app/api/trip/route';
import { NextRequest } from 'next/server';
import GtfsRealtimeBindings from 'gtfs-realtime-bindings';

// Mock the environment variable
process.env.TFNSW_API_KEY = 'mock-key';

describe('Dynamic Feed Resolution & Timeout Engine', () => {
  it('Gracefully drops a lagging bus feed but keeps the Train data intact', async () => {
    // 1. Mock global fetch
    const originalFetch = global.fetch;
    
    global.fetch = vi.fn().mockImplementation(async (url: RequestInfo | URL, init?: RequestInit) => {
      const urlStr = url.toString();
      
      // Mock the Trip Planner response to return a multi-modal journey (Train + Bus)
      if (urlStr.includes('/v1/tp/trip')) {
        return {
          ok: true,
          json: async () => ({
            journeys: [{
              legs: [
                { transportation: { product: { class: 1 } }, origin: {}, destination: {} }, // Train
                { transportation: { product: { class: 5 } }, origin: {}, destination: {} }  // Bus
              ]
            }]
          })
        };
      }
      
      // Mock the Sydneytrains feed to return immediately with an empty FeedMessage
      if (urlStr.includes('sydneytrains')) {
        const payload = GtfsRealtimeBindings.transit_realtime.FeedMessage.encode({
          header: { gtfsRealtimeVersion: "2.0" },
          entity: []
        }).finish();
        return {
          ok: true,
          arrayBuffer: async () => payload
        };
      }
      
      // MOCK THE TIMEOUT: If it's a 'buses' feed, delay artificially to trigger the AbortController
      if (urlStr.includes('buses')) {
        return new Promise((resolve, reject) => {
          const timeoutId = setTimeout(() => {
            resolve({ ok: true, arrayBuffer: async () => new Uint8Array() });
          }, 2500); // Wait 2.5s (Past the 1800ms limit)
          
          // Listen to AbortController signal
          if (init?.signal) {
            init.signal.addEventListener('abort', () => {
              clearTimeout(timeoutId);
              reject(new DOMException('Aborted', 'AbortError'));
            });
          }
        });
      }
      
      return { ok: true, arrayBuffer: async () => new Uint8Array() };
    });

    // 2. Trigger the API Route
    const req = new NextRequest('http://localhost:3000/api/trip?originId=Sefton&destinationId=Bondi');
    
    const startTime = Date.now();
    const response = await GET(req);
    const endTime = Date.now();
    
    // Restore fetch
    global.fetch = originalFetch;

    // 3. Verify the AbortController clamped the execution time
    const executionTime = endTime - startTime;
    
    // The fetch timeout is 1800ms, so execution should be around 1800-1900ms, 
    // definitely less than the 2500ms lag we injected.
    expect(executionTime).toBeLessThan(2300);
    
    // 4. Verify the API Route did NOT crash and returned a 200 OK with the journeys
    expect(response.status).toBe(200);
    const data = await response.json();
    expect(data.journeys).toBeDefined();
    expect(data.journeys.length).toBe(1);
  });
});
