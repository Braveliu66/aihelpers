//! 性别不限和同性意愿可以形成奇环，不能将人群预先划分成左右两侧。
//! 先按分数选边，再用 Edmonds 增广路补齐最大配对数。最后在不减员的前提下
//! 交换两组搭配改善分数。只保证配对数最优，不宣称全图权重最优。
use std::cmp::Reverse;

const FREE: usize = usize::MAX;

#[derive(Clone, Copy)]
struct Edge {
    to: u32,
    quality: u32,
}

pub(crate) struct Graph {
    edges: Vec<Vec<Edge>>,
}

impl Graph {
    pub(crate) fn new(n: usize) -> Self {
        Self {
            edges: vec![vec![]; n],
        }
    }

    pub(crate) fn connect(&mut self, a: usize, b: usize, quality: u32) {
        self.edges[a].push(Edge {
            to: b as u32,
            quality,
        });
        self.edges[b].push(Edge {
            to: a as u32,
            quality,
        });
    }

    pub(crate) fn pairs(mut self) -> Vec<(usize, usize)> {
        let n = self.edges.len();
        let mut order: Vec<_> = (0..n).filter(|&i| !self.edges[i].is_empty()).collect();
        for row in &mut self.edges {
            row.sort_unstable_by_key(|e| (Reverse(e.quality), e.to));
        }
        order.sort_by_key(|&i| self.edges[i].len());
        let mut mate = vec![FREE; n];
        for &i in &order {
            if mate[i] == FREE
                && let Some(edge) = self.edges[i].iter().find(|e| mate[e.to as usize] == FREE)
            {
                mate[i] = edge.to as usize;
                mate[edge.to as usize] = i;
            }
        }
        for i in order {
            if mate[i] == FREE {
                self.augment(i, &mut mate);
            }
        }
        self.improve(&mut mate);
        mate.into_iter()
            .enumerate()
            .filter(|&(i, j)| j != FREE && i < j)
            .collect()
    }

    fn augment(&self, root: usize, mate: &mut [usize]) {
        let n = mate.len();
        let mut tree = Tree {
            base: (0..n).collect(),
            parent: vec![FREE; n],
            mate,
        };
        let mut active = vec![false; n];
        let mut queue = vec![root];
        active[root] = true;
        let mut head = 0;
        while head < queue.len() {
            let i = queue[head];
            head += 1;
            for edge in &self.edges[i] {
                let j = edge.to as usize;
                if tree.base[i] == tree.base[j] || tree.mate[i] == j {
                    continue;
                }
                if active[j] {
                    // 偶层之间遇到边，缩合到最近公共祖先，奇环内所有点都可继续找出口。
                    let ancestor = tree.ancestor(i, j);
                    let mut inside = vec![false; n];
                    tree.mark_path(i, j, ancestor, &mut inside);
                    tree.mark_path(j, i, ancestor, &mut inside);
                    for (k, b) in tree.base.iter_mut().enumerate() {
                        if inside[*b] {
                            *b = ancestor;
                            if !active[k] {
                                active[k] = true;
                                queue.push(k);
                            }
                        }
                    }
                } else if tree.parent[j] == FREE {
                    tree.parent[j] = i;
                    if tree.mate[j] == FREE {
                        // 沿交替路翻转，增加一个配对。
                        let parent = tree.parent;
                        let mut cur = j;
                        while cur != FREE {
                            let prev = parent[cur];
                            let next = mate[prev];
                            mate[prev] = cur;
                            mate[cur] = prev;
                            cur = next;
                        }
                        return;
                    }
                    active[tree.mate[j]] = true;
                    queue.push(tree.mate[j]);
                }
            }
        }
    }

    fn improve(&self, mate: &mut [usize]) {
        let mut score = vec![0; mate.len()];
        for (i, row) in self.edges.iter().enumerate() {
            if let Some(e) = row.iter().find(|e| e.to as usize == mate[i]) {
                score[i] = e.quality as i32;
            }
        }
        let mut other = vec![None; mate.len()];
        for i in 0..mate.len() {
            let a = mate[i];
            if a == FREE {
                continue;
            }
            for e in &self.edges[a] {
                other[e.to as usize] = Some(e.quality as i32);
            }
            let mut gain = 0;
            let mut swap = None;
            for edge in &self.edges[i] {
                let j = edge.to as usize;
                if j == a {
                    continue;
                }
                let b = mate[j];
                let alt = if b == FREE {
                    0
                } else if let Some(v) = other[b] {
                    v
                } else {
                    continue;
                };
                let new = edge.quality as i32;
                let delta = new + alt - score[i] - score[j];
                if delta > gain {
                    gain = delta;
                    swap = Some((j, b, new, alt));
                }
            }
            for e in &self.edges[a] {
                other[e.to as usize] = None;
            }
            if let Some((j, b, new, alt)) = swap {
                mate[i] = j;
                mate[j] = i;
                score[i] = new;
                score[j] = new;
                mate[a] = b;
                score[a] = alt;
                if b != FREE {
                    mate[b] = a;
                    score[b] = alt;
                }
            }
        }
    }
}

struct Tree<'a> {
    base: Vec<usize>,
    parent: Vec<usize>,
    mate: &'a [usize],
}

impl Tree<'_> {
    fn ancestor(&self, mut i: usize, mut j: usize) -> usize {
        let mut seen = vec![false; self.base.len()];
        loop {
            i = self.base[i];
            seen[i] = true;
            if self.mate[i] == FREE {
                break;
            }
            i = self.parent[self.mate[i]];
        }
        loop {
            j = self.base[j];
            if seen[j] {
                return j;
            }
            j = self.parent[self.mate[j]];
        }
    }

    fn mark_path(&mut self, mut v: usize, mut child: usize, base: usize, inside: &mut [bool]) {
        while self.base[v] != base {
            let matched = self.mate[v];
            inside[self.base[v]] = true;
            inside[self.base[matched]] = true;
            self.parent[v] = child;
            child = matched;
            v = self.parent[matched];
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn augments_past_highest_scoring_single_pair() {
        let mut graph = Graph::new(4);
        graph.connect(0, 1, 100);
        graph.connect(0, 2, 91);
        graph.connect(1, 3, 90);
        assert_eq!(graph.pairs(), [(0, 2), (1, 3)]);
    }

    #[test]
    fn improves_total_without_sacrificing_count() {
        let mut graph = Graph::new(4);
        graph.connect(0, 1, 100);
        graph.connect(0, 2, 98);
        graph.connect(1, 3, 98);
        graph.connect(2, 3, 71);
        assert_eq!(graph.pairs(), [(0, 2), (1, 3)]);
    }

    // 穷举六个顶点的全部无向图，与枚举所有可能配对的结果对照，含奇环。
    #[test]
    fn general_graph_reaches_maximum_cardinality() {
        fn optimum(edges: &[u8], left: u8) -> usize {
            if left == 0 {
                return 0;
            }
            let i = left.trailing_zeros() as usize;
            let remaining = left ^ (1 << i);
            let mut best = optimum(edges, remaining);
            let mut options = remaining & edges[i];
            while options > 0 {
                let j = options.trailing_zeros();
                best = best.max(1 + optimum(edges, remaining ^ (1 << j)));
                options &= options - 1;
            }
            best
        }
        for mut mask in 0..(1u32 << 15) {
            let mut graph = Graph::new(6);
            let mut edges = [0u8; 6];
            for i in 0..6 {
                for j in i + 1..6 {
                    if mask & 1 == 1 {
                        graph.connect(i, j, (100 - i * 6 - j) as u32);
                        edges[i] |= 1 << j;
                        edges[j] |= 1 << i;
                    }
                    mask >>= 1;
                }
            }
            let pairs = graph.pairs();
            assert_eq!(pairs.len(), optimum(&edges, 63));
            let mut used = 0;
            for (i, j) in pairs {
                assert!(edges[i] & (1 << j) != 0);
                let pair = (1 << i) | (1 << j);
                assert_eq!(used & pair, 0);
                used |= pair;
            }
        }
    }
}
