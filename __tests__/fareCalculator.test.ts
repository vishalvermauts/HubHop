import { describe, it, expect } from 'vitest';
import { calculateOpalFare, getDistanceBand } from '../src/utils/fareCalculator';

describe('Opal Fare Calculator - Core Business Logic', () => {
  it('Validates Katoomba (BMT) triggers 6:00 AM AM-Peak window shift and Band 5', () => {
    // Distance from Central to Katoomba is > 65km (approx 110km)
    // Intercity lines (BMT) peak starts at 6:00 AM instead of 6:30 AM.
    const tapOnTime = new Date('2025-07-02T06:15:00+10:00'); // Wednesday 6:15 AM
    const result = calculateOpalFare({
      mode: 'train',
      distanceKm: 110,
      origin: 'Central Station',
      destination: 'Katoomba Station',
      tapOnTime,
      lineName: 'BMT',
      cardType: 'adult'
    });

    expect(result.details.distanceBand).toBe(5);
    expect(result.details.peakPeriod).toBe(true);
    expect(result.totalFare).toBe(10.66); // Band 5 Peak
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
