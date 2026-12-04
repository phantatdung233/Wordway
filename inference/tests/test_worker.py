import pytest

from wordway_inference import WorkerConfig, evaluate_worker_readiness


def test_worker_readiness_passes_without_gpu_dependency() -> None:
    config = WorkerConfig(queue_name="wordway-cloud-asks")

    readiness = evaluate_worker_readiness(config)

    assert readiness.ready is True
    assert readiness.queue_name == "wordway-cloud-asks"
    assert readiness.execution_mode == "cpu-only"
    assert readiness.persists_learner_media is False


def test_worker_rejects_persisting_learner_media_per_adr_0001() -> None:
    with pytest.raises(ValueError, match="learner media"):
        WorkerConfig(queue_name="wordway-cloud-asks", persist_learner_media=True)


def test_worker_rejects_blank_queue_name() -> None:
    with pytest.raises(ValueError, match="queue_name"):
        WorkerConfig(queue_name="   ")
