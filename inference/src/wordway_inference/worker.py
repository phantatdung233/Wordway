from dataclasses import dataclass
from typing import Literal

ExecutionMode = Literal["cpu-only", "gpu"]


@dataclass(frozen=True)
class WorkerConfig:
    queue_name: str
    require_gpu: bool = False
    persist_learner_media: bool = False

    def __post_init__(self) -> None:
        if not self.queue_name.strip():
            raise ValueError("queue_name must be a non-empty string")
        if self.persist_learner_media:
            raise ValueError("Wordway inference workers must never persist learner media to disk")


@dataclass(frozen=True)
class WorkerReadiness:
    ready: bool
    queue_name: str
    execution_mode: ExecutionMode
    persists_learner_media: bool


def evaluate_worker_readiness(config: WorkerConfig) -> WorkerReadiness:
    execution_mode: ExecutionMode = "gpu" if config.require_gpu else "cpu-only"
    return WorkerReadiness(
        ready=not config.require_gpu,
        queue_name=config.queue_name.strip(),
        execution_mode=execution_mode,
        persists_learner_media=config.persist_learner_media,
    )
