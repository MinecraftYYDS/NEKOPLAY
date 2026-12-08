package cc.catsuki.nekoplay.props

import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map

/**
 * [items] 的任意子集（空集和全集都会出现）。每个元素抛一次硬币：
 * Arb.set 在值域很小、要的大小等于值域时会抽不满而抛 "target size requirement could not be satisfied"。
 */
fun <T> subsets(items: List<T>): Arb<Set<T>> =
    Arb.list(Arb.boolean(), items.size..items.size).map { mask -> items.filterIndexed { i, _ -> mask[i] }.toSet() }
