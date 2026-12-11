import { describe, expect, it, vi } from 'vitest'
import { asPage, listAllPages, type Page } from './page'

describe('asPage', () => {
  it('defaults the size and counts pages from the content', () => {
    expect(asPage(['a', 'b', 'c'])).toMatchObject({ size: 20, totalElements: 3, totalPages: 1, page: 0 })
    expect(asPage([])).toMatchObject({ totalElements: 0, totalPages: 0, size: 20 })
    expect(asPage(['a', 'b', 'c'], { size: 2 })).toMatchObject({ size: 2, totalPages: 2 })
    expect(asPage([], { size: 0, totalElements: 0 })).toMatchObject({ size: 0, totalPages: 0 })
  })
})

describe('listAllPages', () => {
  it('concatenates two pages until totalElements', async () => {
    const fetchPage = vi.fn(async (page: number, size: number): Promise<Page<string>> => {
      if (page === 0) {
        return asPage(Array.from({ length: size }, (_, i) => `a${i}`), {
          page,
          size,
          totalElements: 150,
        })
      }
      return asPage(Array.from({ length: 50 }, (_, i) => `b${i}`), {
        page,
        size,
        totalElements: 150,
      })
    })

    const all = await listAllPages(fetchPage, 100)
    expect(all).toHaveLength(150)
    expect(fetchPage).toHaveBeenCalledTimes(2)
    expect(fetchPage).toHaveBeenNthCalledWith(1, 0, 100)
    expect(fetchPage).toHaveBeenNthCalledWith(2, 1, 100)
  })

  it('stops when a page is empty before totalElements', async () => {
    const fetchPage = vi.fn(async (page: number): Promise<Page<string>> => {
      if (page === 0) {
        return asPage(['only'], { totalElements: 50, size: 100 })
      }
      return asPage([], { page, size: 100, totalElements: 50, totalPages: 1 })
    })

    const all = await listAllPages(fetchPage, 100)
    expect(all).toEqual(['only'])
    expect(fetchPage).toHaveBeenCalledTimes(2)
  })

  it('treats a missing page content as empty', async () => {
    const fetchPage = vi.fn(async (): Promise<Page<string>> => ({ content: undefined as unknown as string[] }))
    await expect(listAllPages(fetchPage, 10)).resolves.toEqual([])
    expect(fetchPage).toHaveBeenCalledTimes(1)
  })
})
