"""Choosing the sign reader with SIGN_READER, and reading its settings. No real calls are made."""

import pytest

from app.config import load_settings
from app.gemini_reader import GeminiReader
from app.groq_reader import GroqReader
from app.openrouter_reader import OpenRouterReader
from app.reader_factory import build_sign_reader
from tests.fakes import fast_limiter

ALL_VARS = ["SIGN_READER", "OPENROUTER_API_KEY", "OPENROUTER_MODELS", "GEMINI_API_KEY", "GEMINI_MODEL",
            "GROQ_API_KEY", "GROQ_MODELS", "SIGN_MIN_INTERVAL_S", "SIGN_CACHE_DIR", "CLIP_MODEL", "PORT"]


@pytest.fixture
def env(monkeypatch, tmp_path):
    """Clears every setting and points load_settings at a .env that does not exist, so the
    developer's own model-server/.env can't leak into a test. Returns a function to set values."""
    for name in ALL_VARS:
        monkeypatch.delenv(name, raising=False)

    def settings(**values):
        for name, value in values.items():
            monkeypatch.setenv(name, value)
        return load_settings(env_file=tmp_path / "missing.env")

    return settings


class TestWhichReader:
    def test_gemini_flash_lite_is_the_default(self, env):
        s = env(GEMINI_API_KEY="k")
        assert s.sign_reader == "gemini"
        assert s.gemini_model == "gemini-3.1-flash-lite"
        reader, description = build_sign_reader(s, fast_limiter())
        assert isinstance(reader, GeminiReader)
        assert "gemini-3.1-flash-lite" in description

    def test_the_gemini_model_can_be_changed(self, env):
        assert env(GEMINI_MODEL="gemini-3.8-flash").gemini_model == "gemini-3.8-flash"

    def test_sign_reader_gemini_gives_the_gemini_reader(self, env):
        reader, _ = build_sign_reader(env(SIGN_READER="gemini", GEMINI_API_KEY="k"), fast_limiter())
        assert isinstance(reader, GeminiReader)
        assert reader.name == "gemini"

    def test_sign_reader_openrouter_gives_the_openrouter_reader(self, env):
        reader, _ = build_sign_reader(env(SIGN_READER="openrouter", OPENROUTER_API_KEY="k",
                                          OPENROUTER_MODELS="a/b:free"), fast_limiter())
        assert isinstance(reader, OpenRouterReader)
        assert reader.name == "openrouter"

    def test_the_value_is_not_case_or_space_sensitive(self, env):
        assert env(SIGN_READER="  Gemini ").sign_reader == "gemini"

    def test_an_unknown_reader_is_refused_at_startup(self, env):
        with pytest.raises(ValueError, match="SIGN_READER"):
            env(SIGN_READER="tesseract")


class TestMissingSettings:
    def test_openrouter_without_a_key_gives_no_reader_and_says_why(self, env):
        reader, reason = build_sign_reader(env(SIGN_READER="openrouter", OPENROUTER_MODELS="a/b:free"), fast_limiter())
        assert reader is None
        assert "OPENROUTER_API_KEY" in reason

    def test_openrouter_without_models_gives_no_reader_and_says_why(self, env):
        reader, reason = build_sign_reader(env(SIGN_READER="openrouter", OPENROUTER_API_KEY="k"), fast_limiter())
        assert reader is None
        assert "OPENROUTER_MODELS" in reason

    def test_gemini_without_a_key_gives_no_reader_and_says_why(self, env):
        reader, reason = build_sign_reader(env(SIGN_READER="gemini"), fast_limiter())
        assert reader is None
        assert "GEMINI_API_KEY" in reason


class TestModelList:
    def test_comma_separated_in_order_with_spaces_and_blanks_ignored(self, env):
        s = env(OPENROUTER_MODELS=" a/one:free, b/two:free ,,c/three:free, ")
        assert s.openrouter_models == ("a/one:free", "b/two:free", "c/three:free")

    def test_empty_is_an_empty_tuple(self, env):
        assert env().openrouter_models == ()

    def test_a_model_that_is_not_free_is_refused(self, env):
        with pytest.raises(ValueError, match=":free"):
            env(OPENROUTER_MODELS="a/one:free,b/paid-model")


class TestCacheFolder:
    def test_defaults_to_data_cache_signs_at_the_repo_root(self, env):
        s = env()
        assert s.sign_cache_dir.parts[-3:] == ("data", "cache", "signs")
        assert (s.sign_cache_dir.parent.parent.parent / "model-server").is_dir()

    def test_can_be_moved_with_sign_cache_dir(self, env, tmp_path):
        assert env(SIGN_CACHE_DIR=str(tmp_path)).sign_cache_dir == tmp_path


class TestGroq:
    def test_sign_reader_groq_gives_the_groq_reader_with_the_default_model(self, env):
        reader, description = build_sign_reader(env(SIGN_READER="groq", GROQ_API_KEY="k"), fast_limiter())
        assert isinstance(reader, GroqReader)
        assert reader.name == "groq"
        assert reader.models == ("qwen/qwen3.8-27b",)
        assert "groq" in description

    def test_groq_models_in_order(self, env):
        s = env(SIGN_READER="groq", GROQ_API_KEY="k", GROQ_MODELS=" a/one , b/two ")
        assert s.groq_models == ("a/one", "b/two")

    def test_groq_without_a_key_gives_no_reader_and_says_why(self, env):
        reader, reason = build_sign_reader(env(SIGN_READER="groq"), fast_limiter())
        assert reader is None
        assert "GROQ_API_KEY" in reason


class TestSpacing:
    def test_groq_waits_twenty_five_seconds_between_calls_by_default(self, env):
        # 7,000 input tokens a minute and about 2,360 a photo: 20 s gaps (3 a minute) went over
        assert env(SIGN_READER="groq").sign_min_interval_s == 25.0

    def test_openrouter_and_gemini_wait_three_seconds(self, env):
        assert env().sign_min_interval_s == 3.0
        assert env(SIGN_READER="gemini").sign_min_interval_s == 3.0

    def test_the_spacing_can_be_set(self, env):
        assert env(SIGN_READER="groq", SIGN_MIN_INTERVAL_S="12.5").sign_min_interval_s == 12.5

    @pytest.mark.parametrize("value", ["-1", "soon"])
    def test_a_bad_spacing_is_refused_at_startup(self, env, value):
        with pytest.raises(ValueError, match="SIGN_MIN_INTERVAL_S"):
            env(SIGN_MIN_INTERVAL_S=value)
