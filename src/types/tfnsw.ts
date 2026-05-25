// ─────────────────────────────────────────────────────────────────────────────
// TfNSW Trip Planner API – rapidJSON TypeScript Interfaces
// ─────────────────────────────────────────────────────────────────────────────

// ── Stop Finder ──────────────────────────────────────────────────────────────

export interface StopFinderLocation {
  id: string;
  name: string;
  disassembledName?: string;
  coord?: [number, number];
  type?: string;
  matchQuality?: number;
  isBest?: boolean;
  assignedStops?: AssignedStop[];
  productClasses?: number[];
  parent?: {
    id: string;
    name: string;
    type: string;
  };
}

export interface AssignedStop {
  id: string;
  name: string;
  type: string;
  coord?: [number, number];
  duration?: number;
  distance?: number;
}

export interface StopFinderResponse {
  version?: string;
  locations?: StopFinderLocation[];
}

// ── Trip Planner ──────────────────────────────────────────────────────────────

export interface TripLocation {
  id?: string;
  name: string;
  type?: string;
  coord?: [number, number];
  isGlobalId?: boolean;
  departureTimePlanned?: string;  // ISO 8601 e.g. "2024-05-24T17:10:00+10:00"
  departureTimeEstimated?: string;
  arrivalTimePlanned?: string;
  arrivalTimeEstimated?: string;
  delay?: number;
  realtimeTrip?: {
    delay?: number;
  };
  properties?: Record<string, unknown>;
  parent?: {
    id: string;
    name: string;
    type: string;
  };
}

export interface Transportation {
  id?: string;
  name?: string;
  disassembledName?: string;
  number?: string;
  description?: string;
  product?: {
    id?: number;
    class?: number;
    name?: string;
    iconId?: number;
  };
  operator?: {
    id?: string;
    name?: string;
    publicCode?: string;
  };
  destination?: {
    id?: string;
    name?: string;
  };
  properties?: {
    RealtimeTripId?: string;
    WheelchairAccess?: string;
    vehicleId?: string;
    trainNumber?: string;
    realtimeDelay?: number;
    delay?: number;
    [key: string]: unknown;
  };
}

export interface StopSequence {
  id?: string;
  name?: string;
  coord?: [number, number];
  departureTimePlanned?: string;
  departureTimeEstimated?: string;
  arrivalTimePlanned?: string;
  arrivalTimeEstimated?: string;
  delay?: number;
  properties?: {
    realtimeDelay?: number;
    [key: string]: unknown;
  };
  parent?: {
    id: string;
    name?: string;
    type?: string;
  };
}

export interface TripLeg {
  duration: number;           // seconds
  isRealtimeControlled?: boolean;
  realtimeStatus?: string[];  // e.g. ["SCHEDULED"] or ["REALTIME"]
  origin: TripLocation;
  destination: TripLocation;
  distance?: number;
  occupancyStatus?: number;
  liveVehicleLocation?: { latitude: number; longitude: number; bearing?: number };
  transportation?: Transportation;
  stopSequence?: StopSequence[];
  interchange?: {
    type?: number;
    desc?: string;
    coords?: [number, number][];
  };
  infos?: unknown[];
  properties?: {
    realtimeDelay?: number;
    delay?: number;
    realtimeStatus?: string;
    [key: string]: unknown;
  };
  // Walking leg specific
  footPathInfo?: Array<{
    position?: string;
    duration?: number;
    footPathElem?: Array<{
      name?: string;
      type?: string;
      level?: string;
      description?: string;
    }>;
  }>;
}

export interface Journey {
  rating?: number;
  isAdditional?: boolean;
  interchanges?: number;
  legs: TripLeg[];
}

export interface TripResponse {
  version?: string;
  journeys?: Journey[];
  systemMessages?: unknown[];
}

// ── Derived / UI ──────────────────────────────────────────────────────────────

export interface SavedRoute {
  id: string;
  label: string;
  origin: { id: string; name: string };
  destination: { id: string; name: string };
  createdAt: number;
}

export interface StopOption {
  id: string;
  name: string;
  type?: string;
}
