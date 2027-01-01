import type { ReviewItem } from '@/api'

/**
 * 按 replyToId 排列一条评论下的回复：回复排在它回复的那条后面，并补上对方的昵称。
 * 没有 replyToId、找不到对方（还没加载到）的保持原来的位置；互相回复成环的排在最后，不补昵称
 */
export function threadReplies(root: ReviewItem, replies: ReviewItem[]): ReviewItem[] {
  if (!replies.some((r) => r.replyToId)) return replies
  const rootId = root.id?.trim()
  // id 重复时无法确定是哪一条，按找不到处理
  const byId = new Map<string, number | null>()
  replies.forEach((r, i) => {
    const id = r.id?.trim()
    if (id) byId.set(id, byId.has(id) ? null : i)
  })
  const children = new Map<number, number[]>()
  const roots: number[] = []
  replies.forEach((r, i) => {
    const target = r.replyToId?.trim()
    const parent = !target || target === rootId ? null : byId.get(target) ?? null
    if (parent === null) roots.push(i)
    else if (children.has(parent)) children.get(parent)!.push(i)
    else children.set(parent, [i])
  })
  const nameOf = (r: ReviewItem) => {
    const target = r.replyToId?.trim()
    if (!target) return null
    if (target === rootId) return root.name
    const i = byId.get(target)
    return i == null ? null : replies[i].name
  }
  const out: ReviewItem[] = []
  const visited = new Set<number>()
  const pending = roots.reverse()
  while (pending.length) {
    const i = pending.pop()!
    visited.add(i)
    const r = replies[i]
    out.push(r.replyToName ? r : { ...r, replyToName: nameOf(r) || null })
    pending.push(...[...(children.get(i) ?? [])].reverse())
  }
  replies.forEach((r, i) => {
    if (!visited.has(i)) out.push(r)
  })
  return out
}
