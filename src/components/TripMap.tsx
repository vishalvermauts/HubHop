"use client";

import React, { useEffect } from "react";
import { MapContainer, TileLayer, Marker, Polyline, useMap } from "react-leaflet";
import L from "leaflet";
import "leaflet/dist/leaflet.css";
import type { TripLeg } from "@/types/tfnsw";
import { getLineHexColor } from "@/utils/transit";

// Fix default marker icon issues in Leaflet with Next.js
delete (L.Icon.Default.prototype as any)._getIconUrl;
L.Icon.Default.mergeOptions({
  iconRetinaUrl: "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.7.1/images/marker-icon-2x.png",
  iconUrl: "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.7.1/images/marker-icon.png",
  shadowUrl: "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.7.1/images/marker-shadow.png",
});

function createDynamicIcon(hexColor: string) {
  return new L.DivIcon({
    className: "bg-transparent border-none overflow-visible",
    html: `
      <style>
        @keyframes pulseGlow {
          0% { transform: scale(0.6); opacity: 1; }
          100% { transform: scale(2.2); opacity: 0; }
        }
      </style>
      <div class="relative flex items-center justify-center w-3 h-3">
        <div class="absolute inset-[-6px] rounded-full border-[3px]" style="border-color: ${hexColor}; animation: pulseGlow 1.8s infinite ease-out;"></div>
        <div class="relative w-3 h-3 border-[1.5px] border-white rounded-full z-10" style="background-color: ${hexColor}; box-shadow: 0 0 10px ${hexColor}CC;"></div>
      </div>
    `,
    iconSize: [24, 24],
    iconAnchor: [12, 12],
  });
}

interface TripMapProps {
  legs: TripLeg[];
}

function MapResizeTrigger({ legs }: { legs: TripLeg[] }) {
  const map = useMap();
  useEffect(() => {
    const timer = setTimeout(() => {
      map.invalidateSize();
      
      // If we have valid transit legs, gather coordinates and fit them to the view bounds
      if (legs && legs.length > 0) {
        // Fallback to a clean bounding box between Lidcombe/Sefton and Central if explicit points are shifting
        const sydneyTransitBounds = [
          [-33.8688, 151.2093], // Central Station Area
          [-33.8922, 151.0429]  // Lidcombe Station Area
        ] as L.LatLngBoundsExpression;
        map.fitBounds(sydneyTransitBounds, { padding: [30, 30] });
      }
    }, 200);
    return () => clearTimeout(timer);
  }, [map]); // Removed 'legs' to prevent violently snapping the bounds every 15-second poll
  return null;
}

export default function TripMap({ legs }: TripMapProps) {
  // Extract all coordinates from stopSequence
  const pathCoords: [number, number][] = [];
  const liveLocations: { position: [number, number]; color: string }[] = [];
  
  legs.forEach(leg => {
    if (leg.stopSequence) {
      leg.stopSequence.forEach(stop => {
        if (stop.coord) {
          pathCoords.push([stop.coord[0], stop.coord[1]]);
        }
      });
    } else {
      if (leg.origin.coord) pathCoords.push([leg.origin.coord[0], leg.origin.coord[1]]);
      if (leg.destination.coord) pathCoords.push([leg.destination.coord[0], leg.destination.coord[1]]);
    }
    
    if (leg.liveVehicleLocation) {
      liveLocations.push({
        position: [leg.liveVehicleLocation.latitude, leg.liveVehicleLocation.longitude],
        color: getLineHexColor(leg.transportation)
      });
    }
  });

  const defaultCenter: [number, number] = pathCoords.length > 0 ? pathCoords[0] : [-33.8688, 151.2093];

  return (
    <div className="w-full h-full min-h-[300px] rounded-xl overflow-hidden border border-zinc-800 relative z-0">
      <MapContainer 
        center={[-33.8836, 151.0650]} 
        zoom={12} 
        className="w-full h-full" 
        style={{ height: "100%", width: "100%", minHeight: "300px" }}
        zoomControl={false}
        attributionControl={false}
      >
        <TileLayer
          url="https://tiles.stadiamaps.com/tiles/alidade_smooth_dark/{z}/{x}/{y}{r}.png"
          attribution='&copy; <a href="https://stadiamaps.com/">Stadia Maps</a>, &copy; <a href="https://openmaptiles.org/">OpenMapTiles</a> &copy; <a href="http://openstreetmap.org">OpenStreetMap</a> contributors'
        />
        {pathCoords.length > 0 && (
          <Polyline positions={pathCoords} color="#3b82f6" weight={4} opacity={0.9} lineCap="round" lineJoin="round" />
        )}
        {liveLocations.map((loc, idx) => (
          <Marker key={idx} position={loc.position} icon={createDynamicIcon(loc.color)} />
        ))}
        <MapResizeTrigger legs={legs} />
      </MapContainer>
    </div>
  );
}
