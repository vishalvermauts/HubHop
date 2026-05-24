"use client";

import React, { useState, useRef, useEffect } from "react";
import { MapPin, ArrowLeftRight, Search, X, Loader2 } from "lucide-react";
import { useDebounce } from "@/hooks/useDebounce";
import type { StopOption, StopFinderResponse } from "@/types/tfnsw";

interface RoutePlannerProps {
  origin: StopOption | null;
  destination: StopOption | null;
  onOriginChange: (stop: StopOption | null) => void;
  onDestinationChange: (stop: StopOption | null) => void;
  onSearch: () => void;
  isLoading?: boolean;
}

interface StopInputProps {
  label: string;
  icon: React.ReactNode;
  placeholder: string;
  value: StopOption | null;
  onChange: (stop: StopOption | null) => void;
  id: string;
}

function StopInput({ label, icon, placeholder, value, onChange, id }: StopInputProps) {
  const [query, setQuery] = useState(value?.name ?? "");
  const [suggestions, setSuggestions] = useState<StopOption[]>([]);
  const [isFetching, setIsFetching] = useState(false);
  const [isOpen, setIsOpen] = useState(false);
  const debouncedQuery = useDebounce(query, 300);
  const inputRef = useRef<HTMLInputElement>(null);
  const dropdownRef = useRef<HTMLDivElement>(null);

  // Sync external value changes (e.g., swap or saved route load)
  useEffect(() => {
    setQuery(value?.name ?? "");
  }, [value]);

  // Fetch suggestions when debounced query changes
  useEffect(() => {
    if (debouncedQuery.trim().length < 2) {
      setSuggestions([]);
      setIsOpen(false);
      return;
    }
    // Don't re-fetch if query matches selected value
    if (value && debouncedQuery === value.name) return;

    const controller = new AbortController();
    setIsFetching(true);

    fetch(`/api/stop-finder?query=${encodeURIComponent(debouncedQuery)}`, {
      signal: controller.signal,
    })
      .then((r) => r.json())
      .then((data: StopFinderResponse) => {
        const stops: StopOption[] = (data.locations || []).map((loc) => ({
          id: loc.id,
          name: loc.disassembledName || loc.name,
          type: loc.type,
        }));
        setSuggestions(stops);
        setIsOpen(stops.length > 0);
      })
      .catch(() => {/* aborted or error */})
      .finally(() => setIsFetching(false));

    return () => controller.abort();
  }, [debouncedQuery, value]);

  // Close dropdown on outside click
  useEffect(() => {
    const handler = (e: MouseEvent) => {
      if (
        !inputRef.current?.contains(e.target as Node) &&
        !dropdownRef.current?.contains(e.target as Node)
      ) {
        setIsOpen(false);
      }
    };
    document.addEventListener("mousedown", handler);
    return () => document.removeEventListener("mousedown", handler);
  }, []);

  const handleSelect = (stop: StopOption) => {
    onChange(stop);
    setQuery(stop.name);
    setIsOpen(false);
    setSuggestions([]);
  };

  const handleClear = () => {
    onChange(null);
    setQuery("");
    setSuggestions([]);
    setIsOpen(false);
    inputRef.current?.focus();
  };

  return (
    <div className="relative flex-1">
      <label
        htmlFor={id}
        className="block text-xs font-semibold text-zinc-400 mb-1.5 tracking-widest uppercase"
      >
        {label}
      </label>
      <div
        className={`relative flex items-center rounded-xl border transition-all duration-200 ${
          isOpen
            ? "border-blue-500 bg-zinc-900 ring-2 ring-blue-500/20"
            : "border-zinc-700 bg-zinc-900 hover:border-zinc-500"
        }`}
      >
        <span className="absolute left-3 text-zinc-500">{icon}</span>
        <input
          ref={inputRef}
          id={id}
          type="text"
          value={query}
          onChange={(e) => {
            setQuery(e.target.value);
            if (!e.target.value) onChange(null);
          }}
          onFocus={() => suggestions.length > 0 && setIsOpen(true)}
          placeholder={placeholder}
          className="w-full bg-transparent pl-10 pr-10 py-3 text-sm text-zinc-100 placeholder-zinc-600 outline-none rounded-xl"
          autoComplete="off"
          aria-autocomplete="list"
          aria-expanded={isOpen}
          aria-haspopup="listbox"
        />
        <span className="absolute right-3 flex items-center gap-1">
          {isFetching && (
            <Loader2 size={14} className="text-zinc-500 animate-spin" />
          )}
          {value && !isFetching && (
            <button
              onClick={handleClear}
              className="text-zinc-500 hover:text-zinc-300 transition-colors"
              aria-label="Clear selection"
            >
              <X size={14} />
            </button>
          )}
          {value && (
            <span className="w-2 h-2 rounded-full bg-emerald-500 ml-1" title="Stop selected" />
          )}
        </span>
      </div>

      {/* Suggestions Dropdown */}
      {isOpen && (
        <div
          ref={dropdownRef}
          role="listbox"
          className="absolute left-0 right-0 z-50 mt-1.5 rounded-xl border border-zinc-700 bg-zinc-900/95 backdrop-blur-md shadow-xl overflow-hidden"
        >
          {suggestions.map((stop, idx) => (
            <button
              key={stop.id + idx}
              role="option"
              aria-selected={value?.id === stop.id}
              onClick={() => handleSelect(stop)}
              className="flex items-center gap-3 w-full text-left px-4 py-2.5 text-sm text-zinc-200 hover:bg-zinc-800 transition-colors first:rounded-t-xl last:rounded-b-xl group"
            >
              <MapPin
                size={13}
                className="text-zinc-500 group-hover:text-blue-400 transition-colors flex-shrink-0"
              />
              <span className="truncate">{stop.name}</span>
              {stop.type && (
                <span className="ml-auto text-[10px] text-zinc-600 capitalize flex-shrink-0">
                  {stop.type}
                </span>
              )}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

export function RoutePlanner({
  origin,
  destination,
  onOriginChange,
  onDestinationChange,
  onSearch,
  isLoading,
}: RoutePlannerProps) {
  const handleSwap = () => {
    const temp = origin;
    onOriginChange(destination);
    onDestinationChange(temp);
  };

  return (
    <div className="relative">
      {/* Glass card */}
      <div className="rounded-2xl border border-zinc-800 bg-zinc-900/60 backdrop-blur-sm p-5 shadow-2xl">
        <div className="flex items-start gap-3">
          {/* Inputs */}
          <div className="flex-1 flex flex-col gap-3">
            <StopInput
              id="depart-input"
              label="Depart"
              icon={<Search size={15} />}
              placeholder="Search origin station..."
              value={origin}
              onChange={onOriginChange}
            />
            <StopInput
              id="arrive-input"
              label="Arrive"
              icon={<MapPin size={15} />}
              placeholder="Search destination station..."
              value={destination}
              onChange={onDestinationChange}
            />
          </div>

          {/* Swap Button */}
          <div className="flex flex-col items-center justify-center pt-7">
            <button
              onClick={handleSwap}
              disabled={!origin && !destination}
              title="Swap origin and destination"
              className="p-2.5 rounded-xl border border-zinc-700 bg-zinc-800 text-zinc-400
                hover:text-zinc-100 hover:border-blue-500 hover:bg-blue-500/10
                active:scale-90 transition-all duration-150 disabled:opacity-30 disabled:cursor-not-allowed"
              aria-label="Swap origin and destination"
            >
              <ArrowLeftRight size={16} />
            </button>
          </div>
        </div>

        {/* Search Button */}
        <button
          onClick={onSearch}
          disabled={!origin || !destination || isLoading}
          id="search-trips-button"
          className="mt-4 w-full py-3 rounded-xl font-semibold text-sm tracking-wide
            bg-gradient-to-r from-blue-600 to-indigo-600
            hover:from-blue-500 hover:to-indigo-500
            active:scale-[0.98] transition-all duration-150
            disabled:opacity-40 disabled:cursor-not-allowed
            text-white shadow-lg shadow-blue-900/30"
        >
          {isLoading ? (
            <span className="flex items-center justify-center gap-2">
              <Loader2 size={14} className="animate-spin" />
              Searching…
            </span>
          ) : (
            "Search Connections"
          )}
        </button>
      </div>
    </div>
  );
}
