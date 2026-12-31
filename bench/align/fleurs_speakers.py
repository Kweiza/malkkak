"""FLEURS Korean 발화를 사람별로 가른다. FLEURS 에는 성별만 있고 화자 표시가 없다.

임베딩 유사도로 묶는다(평균 연결 군집). 성별이 다른 두 녹음은 한 묶음에 넣지 않는다. 같은 문장을 읽은 두 녹음은
다른 사람이라는 근거가 못 된다: 개발 묶음에서 그런 쌍의 64% 가 한 사람이 두 번 읽은 것으로 보인다.
"""

from __future__ import annotations

import numpy as np
from scipy.cluster.hierarchy import fcluster, linkage
from scipy.spatial.distance import squareform

from asr_bench import FLEURS, Utterance


def load_genders(split: str) -> dict[str, str]:
    rows = (line.split("\t") for line in (FLEURS / f"{split}.tsv").read_text().splitlines())
    return {row[1]: row[6] for row in rows}


def other_gender(utterances: list[Utterance], genders: dict[str, str]) -> np.ndarray:
    gender = np.array([genders[u.file] for u in utterances])
    return gender[:, None] != gender[None]


def group_speakers(embeddings: np.ndarray, different: np.ndarray, threshold: float) -> np.ndarray:
    """발화마다 묶음 번호(1부터). 두 묶음의 평균 유사도가 threshold 이상이면 합친다. different 인 쌍은 합치지 않는다."""
    distance = 1 - embeddings @ embeddings.T
    distance[different] = 1e6
    distance = np.maximum((distance + distance.T) / 2, 0)
    np.fill_diagonal(distance, 0)
    return fcluster(linkage(squareform(distance, checks=False), "average"), 1 - threshold, "distance")


def ambiguous_share(embeddings: np.ndarray, different: np.ndarray, low: float, high: float) -> float:
    """성별이 같은 쌍 가운데 유사도가 두 봉우리 사이(low~high)에 든 비율. 작을수록 문턱값에 기대지 않는다."""
    pairs = np.triu(~different, 1)
    similarity = (embeddings @ embeddings.T)[pairs]
    return float(np.mean((similarity > low) & (similarity < high)))


def separation(embeddings: np.ndarray, groups: np.ndarray, smallest: int) -> tuple[float, float]:
    """(발화와 제 묶음 중심의 유사도 1% 지점, 서로 다른 묶음 중심끼리의 가장 큰 유사도). 작은 묶음은 뺀다."""
    kept = [g for g in np.unique(groups) if np.sum(groups == g) >= smallest]
    centers = np.stack([embeddings[groups == g].mean(0) for g in kept])
    centers /= np.linalg.norm(centers, axis=1, keepdims=True)
    own = np.concatenate([embeddings[groups == g] @ c for g, c in zip(kept, centers)])
    between = centers @ centers.T
    np.fill_diagonal(between, -1)
    return float(np.quantile(own, 0.01)), float(between.max())
