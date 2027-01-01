import { describe, it, expect } from 'vitest';
import { calculateOpalFare, getDistanceBand, isNswPublicHoliday } from '../src/utils/fareCalculator';

describe('Opal Fare Calculator - Core Business Logic', () => {
  it('Computes distance bands accurately across modes', () => {
    expect(getDistanceBand('train', 10)).toBe(1);
    expect(getDistanceBand('train', 10.1)).toBe(2);
    expect(getDistanceBand('bus', 3)).toBe(1);
    expect(getDistanceBand('bus', 8.1)).toBe(3);
    expect(getDistanceBand('ferry', 9)).toBe(1);
    expect(getDistanceBand('ferry', 9.1)).toBe(2);
  });

  it('Validates Katoomba (BMT) and full Intercity line names trigger 6:00 AM AM-Peak window shift', () => {
    // Distance from Central to Katoomba is > 65km (approx 110km)
    // Intercity lines (BMT / "Blue Mountains Line") peak starts at 6:00 AM instead of 6:30 AM.
    const tapOnTime = new Date(2027, 0, 13, 6, 15, 0); // Wednesday 2027-01-13 6:15 AM
    const codeResult = calculateOpalFare({
      mode: 'train',
      distanceKm: 110,
      origin: 'Central Station',
      destination: 'Katoomba Station',
      tapOnTime,
      lineName: 'BMT',
      cardType: 'adult'
    });

    expect(codeResult.details.distanceBand).toBe(5);
    expect(codeResult.details.peakPeriod).toBe(true);
    expect(codeResult.totalFare).toBe(10.66); // Band 5 Peak

    for (const fullName of [
      'Blue Mountains Line',
      'Central Coast & Newcastle Line',
      'South Coast Line',
      'Hunter Line',
      'Southern Highlands Line',
    ]) {
      const fullResult = calculateOpalFare({
        mode: 'train',
        distanceKm: 110,
        origin: 'Central Station',
        destination: 'Katoomba Station',
        tapOnTime,
        lineName: fullName,
        cardType: 'adult'
      });
      expect(fullResult.details.peakPeriod).toBe(true);
      expect(fullResult.totalFare).toBe(10.66);
    }

    // Suburban T1 peak still starts at 6:30 AM
    const suburbanEarly = calculateOpalFare({
      mode: 'train',
      distanceKm: 23,
      origin: 'Central Station',
      destination: 'Parramatta Station',
      tapOnTime,
      lineName: 'T1 North Shore & Western Line',
      cardType: 'adult'
    });
    expect(suburbanEarly.details.peakPeriod).toBe(false);
  });

  it('Treats NSW public holidays (e.g. Australia Day 2027-01-26) as all-day Off-Peak', () => {
    // Tuesday 2027-01-26 08:00 AM wall-clock (Australia Day)
    const australiaDay = new Date(2027, 0, 26, 8, 0, 0);
    expect(isNswPublicHoliday(australiaDay)).toBe(true);

    const holidayResult = calculateOpalFare({
      mode: 'train',
      distanceKm: 20, // + 3.21 CBD = 23.21 -> Band 3
      origin: 'Central Station',
      destination: 'Parramatta Station',
      tapOnTime: australiaDay,
      lineName: 'T1',
      cardType: 'adult'
    });
    expect(holidayResult.details.distanceBand).toBe(3);
    expect(holidayResult.details.peakPeriod).toBe(false);
    expect(holidayResult.totalFare).toBe(4.34);

    // Non-holiday Tuesday at 08:00 AM is Peak ($6.20)
    const normalTuesday = new Date(2027, 0, 19, 8, 0, 0);
    expect(isNswPublicHoliday(normalTuesday)).toBe(false);
    const normalResult = calculateOpalFare({
      mode: 'train',
      distanceKm: 20,
      origin: 'Central Station',
      destination: 'Parramatta Station',
      tapOnTime: normalTuesday,
      lineName: 'T1',
      cardType: 'adult'
    });
    expect(normalResult.details.peakPeriod).toBe(true);
    expect(normalResult.totalFare).toBe(6.20);

    // Additional key NSW public holidays
    expect(isNswPublicHoliday(new Date(2027, 0, 1))).toBe(true);   // New Year's Day
    expect(isNswPublicHoliday(new Date(2027, 2, 26))).toBe(true);  // Good Friday 2027
    expect(isNswPublicHoliday(new Date(2027, 2, 29))).toBe(true);  // Easter Monday 2027
    expect(isNswPublicHoliday(new Date(2027, 5, 14))).toBe(true);  // King's Birthday 2027
    expect(isNswPublicHoliday(new Date(2027, 9, 4))).toBe(true);   // Labour Day 2027
    expect(isNswPublicHoliday(new Date(2026, 11, 28))).toBe(true); // Boxing Day substitute Mon 2026
  });

  it('Liverpool to Central successfully applies the +3.21km CBD increment rule', () => {
    // Liverpool to Central is approx 33km (Band 3 without CBD increment).
    // 33 + 3.21 = 36.21km -> Pushes it into Band 4 (35-65km).
    const tapOnTime = new Date('2025-07-02T12:00:00+10:00'); // Wednesday 12:00 PM (Off-Peak)
    const result = calculateOpalFare({
      mode: 'train',
      distanceKm: 33,
      origin: 'Liverpool Station',
      destination: 'Central Station',
      tapOnTime,
      lineName: 'T2',
      cardType: 'adult'
    });

    expect(result.details.cbdIncrementApplied).toBe(true);
    expect(result.details.adjustedDistance).toBeCloseTo(36.21);
    expect(result.details.distanceBand).toBe(4);
    expect(result.totalFare).toBe(5.79); // Band 4 Off-Peak
  });

  it('Friday, Saturday, and Sunday journeys evaluate strictly to 100% off-peak pricing', () => {
    // Friday at 8:00 AM (normally morning peak Mon-Thu, but off-peak on Friday)
    const fridayTap = new Date('2025-07-04T08:00:00+10:00');
    // Saturday at 5:00 PM (normally afternoon peak Mon-Thu, off-peak on weekend)
    const saturdayTap = new Date('2025-07-05T17:00:00+10:00');
    // Sunday at 7:00 AM
    const sundayTap = new Date('2025-07-06T07:00:00+10:00');

    const params = {
      mode: 'train' as const,
      distanceKm: 15, // Band 2
      origin: 'Strathfield Station',
      destination: 'Parramatta Station',
      lineName: 'T1',
      cardType: 'adult' as const
    };

    const friResult = calculateOpalFare({ ...params, tapOnTime: fridayTap });
    const satResult = calculateOpalFare({ ...params, tapOnTime: saturdayTap });
    const sunResult = calculateOpalFare({ ...params, tapOnTime: sundayTap });

    expect(friResult.details.peakPeriod).toBe(false);
    expect(satResult.details.peakPeriod).toBe(false);
    expect(sunResult.details.peakPeriod).toBe(false);

    // Band 2 off-peak is 3.76
    expect(friResult.totalFare).toBe(3.76);
    expect(satResult.totalFare).toBe(3.76);
    expect(sunResult.totalFare).toBe(3.76);
  });
});
