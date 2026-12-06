import { describe, expect, it, vi, beforeEach } from 'vitest';
import { request } from './http';
import { MOCK_DATA } from '../app/mock';
import { fmt } from '../features/trading/format';

describe('web-client core utilities', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('uses real services by default when VITE_MOCK_DATA is unset', () => {
    expect(MOCK_DATA).toBe(false);
  });

  it('parses JSON response in request()', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        json: async () => ({ symbol: 'ACME', value: 120.5 }),
      }),
    );

    const data = await request<{ symbol: string; value: number }>('/api/s1/api/stocks/ACME');
    expect(data).toEqual({ symbol: 'ACME', value: 120.5 });
  });

  it('extracts RFC 9457 detail on HTTP error', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: false,
        status: 422,
        statusText: 'Unprocessable Entity',
        text: async () => JSON.stringify({ title: 'Rejected', detail: 'Insufficient funds' }),
      }),
    );

    await expect(request('/api/s1/api/orders', { method: 'POST' })).rejects.toThrow(
      'Insufficient funds (422)',
    );
  });

  it('formats prices, quantities, and money values', () => {
    expect(fmt.price(100.5)).toBe('100.50');
    expect(fmt.qty(1000)).toContain('1');
    expect(fmt.money(250)).toContain('250');
  });
});
