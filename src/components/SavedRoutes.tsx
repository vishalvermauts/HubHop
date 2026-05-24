"use client";

import React, { useState } from "react";
import {
  Bookmark,
  Plus,
  Trash2,
  ChevronDown,
  ChevronUp,
  Star,
} from "lucide-react";
import { useLocalStorage } from "@/hooks/useLocalStorage";
import type { SavedRoute, StopOption } from "@/types/tfnsw";

interface SavedRoutesProps {
  onSelectRoute: (origin: StopOption, destination: StopOption) => void;
  currentOrigin: StopOption | null;
  currentDestination: StopOption | null;
}

export function SavedRoutes({
  onSelectRoute,
  currentOrigin,
  currentDestination,
}: SavedRoutesProps) {
  const [routes, setRoutes] = useLocalStorage<SavedRoute[]>(
    "trackahead:saved-routes",
    []
  );
  const [isExpanded, setIsExpanded] = useState(true);
  const [newLabel, setNewLabel] = useState("");
  const [isAdding, setIsAdding] = useState(false);

  const canSave =
    currentOrigin &&
    currentDestination &&
    currentOrigin.id !== currentDestination.id;

  const handleSave = () => {
    if (!canSave) return;
    const label =
      newLabel.trim() ||
      `${currentOrigin!.name} → ${currentDestination!.name}`;

    // Prevent exact duplicate
    const exists = routes.some(
      (r) =>
        r.origin.id === currentOrigin!.id &&
        r.destination.id === currentDestination!.id
    );
    if (exists) {
      setIsAdding(false);
      setNewLabel("");
      return;
    }

    const route: SavedRoute = {
      id: `${Date.now()}`,
      label,
      origin: { id: currentOrigin!.id, name: currentOrigin!.name },
      destination: {
        id: currentDestination!.id,
        name: currentDestination!.name,
      },
      createdAt: Date.now(),
    };
    setRoutes((prev) => [route, ...prev]);
    setIsAdding(false);
    setNewLabel("");
  };

  const handleDelete = (id: string, e: React.MouseEvent) => {
    e.stopPropagation();
    setRoutes((prev) => prev.filter((r) => r.id !== id));
  };

  return (
    <div className="rounded-2xl border border-zinc-800 bg-zinc-900/60 backdrop-blur-sm shadow-xl overflow-hidden">
      {/* Header */}
      <button
        onClick={() => setIsExpanded((p) => !p)}
        className="flex items-center justify-between w-full px-5 py-4 text-left hover:bg-zinc-800/50 transition-colors"
        aria-expanded={isExpanded}
        id="saved-routes-toggle"
      >
        <div className="flex items-center gap-2.5">
          <Star size={15} className="text-amber-400" />
          <span className="text-sm font-semibold text-zinc-200 tracking-wide">
            Saved Routes
          </span>
          {routes.length > 0 && (
            <span className="text-[10px] font-bold bg-zinc-700 text-zinc-300 rounded-full px-2 py-0.5">
              {routes.length}
            </span>
          )}
        </div>
        {isExpanded ? (
          <ChevronUp size={15} className="text-zinc-500" />
        ) : (
          <ChevronDown size={15} className="text-zinc-500" />
        )}
      </button>

      {/* Collapsible body */}
      {isExpanded && (
        <div className="px-5 pb-4 space-y-2">
          {/* Saved route list */}
          {routes.length === 0 ? (
            <p className="text-xs text-zinc-600 py-2 text-center">
              No saved routes yet. Search a trip and save it here.
            </p>
          ) : (
            <ul className="space-y-1.5" role="list" aria-label="Saved routes list">
              {routes.map((route) => (
                <li key={route.id}>
                  {/* ── Route card row ───────────────────────────────────────
                      Using div[role=button] instead of <button> so the delete
                      Trash icon button can be a sibling — HTML forbids
                      interactive elements nested inside <button>. Full keyboard
                      accessibility is preserved via tabIndex + onKeyDown.     */}
                  <div
                    role="button"
                    tabIndex={0}
                    onClick={() =>
                      onSelectRoute(
                        { id: route.origin.id, name: route.origin.name },
                        { id: route.destination.id, name: route.destination.name }
                      )
                    }
                    onKeyDown={(e) => {
                      if (e.key === "Enter" || e.key === " ") {
                        e.preventDefault();
                        onSelectRoute(
                          { id: route.origin.id, name: route.origin.name },
                          { id: route.destination.id, name: route.destination.name }
                        );
                      }
                    }}
                    className="group flex items-center gap-3 w-full text-left rounded-xl px-3 py-2.5
                      border border-zinc-800 bg-zinc-800/40 cursor-pointer select-none
                      hover:border-blue-600/50 hover:bg-blue-950/20
                      active:scale-[0.98] transition-all duration-150
                      focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500/50"
                    aria-label={`Load route: ${route.label}`}
                  >
                    <Bookmark
                      size={13}
                      className="text-zinc-500 group-hover:text-blue-400 transition-colors flex-shrink-0"
                    />
                    <div className="flex-1 min-w-0">
                      <p className="text-xs font-semibold text-zinc-200 truncate">
                        {route.label}
                      </p>
                      <p className="text-[10px] text-zinc-500 truncate mt-0.5">
                        {route.origin.name} → {route.destination.name}
                      </p>
                    </div>
                    {/* Delete button — now a valid sibling, not a nested button */}
                    <button
                      onClick={(e) => {
                        e.stopPropagation(); // prevent triggering the row's onClick
                        handleDelete(route.id, e);
                      }}
                      className="opacity-0 group-hover:opacity-100 text-zinc-600 hover:text-red-400 transition-all p-1 rounded-lg"
                      aria-label={`Delete route: ${route.label}`}
                      type="button"
                    >
                      <Trash2 size={12} />
                    </button>
                  </div>
                </li>
              ))}
            </ul>
          )}

          {/* Add new route */}
          {isAdding ? (
            <div className="flex gap-2 mt-2">
              <input
                type="text"
                value={newLabel}
                onChange={(e) => setNewLabel(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && handleSave()}
                placeholder="Route label (e.g. Daily Commute)..."
                className="flex-1 text-xs bg-zinc-800 border border-zinc-700 rounded-xl px-3 py-2
                  text-zinc-200 placeholder-zinc-600 outline-none
                  focus:border-blue-500 focus:ring-1 focus:ring-blue-500/20 transition-all"
                autoFocus
                id="saved-route-label-input"
              />
              <button
                onClick={handleSave}
                className="text-xs px-3 py-2 rounded-xl bg-blue-600 hover:bg-blue-500 text-white font-semibold transition-colors"
              >
                Save
              </button>
              <button
                onClick={() => {
                  setIsAdding(false);
                  setNewLabel("");
                }}
                className="text-xs px-3 py-2 rounded-xl bg-zinc-700 hover:bg-zinc-600 text-zinc-300 transition-colors"
              >
                Cancel
              </button>
            </div>
          ) : (
            <button
              onClick={() => setIsAdding(true)}
              disabled={!canSave}
              className="flex items-center gap-2 text-xs text-zinc-500 hover:text-zinc-300
                disabled:opacity-30 disabled:cursor-not-allowed
                transition-colors mt-1 px-1"
              title={canSave ? "Save current route" : "Select origin and destination first"}
              id="add-saved-route-button"
            >
              <Plus size={13} />
              Save current route
            </button>
          )}
        </div>
      )}
    </div>
  );
}
