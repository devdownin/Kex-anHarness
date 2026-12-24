"""Chaque dossier de données sous `.kex` a sa place dans le volume de l'image."""

import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCES = ROOT / "src/main/java"


def valeurs_annotees() -> set[str]:
    """Propriétés lues par @Value avec un défaut sous le répertoire personnel."""
    motif = re.compile(r"\$\{(kex\.[a-z0-9.-]+):\$\{user\.home\}/\.kex")
    return {nom for source in SOURCES.rglob("*.java") for nom in motif.findall(source.read_text(encoding="utf-8"))}


class DockerfileStorageTest(unittest.TestCase):
    def test_chaque_dossier_a_sa_variable(self):
        proprietes = valeurs_annotees() | {
            "kex.agent.investigation.store-path",
            "kex.agent.investigation.memory.store-path",
            "kex.agent.argos.proposals.store-path",
        }
        self.assertIn("kex.agent.workspace.storage-directory", proprietes, "le relevé ne trouve plus rien")
        dockerfile = (ROOT / "Dockerfile").read_text(encoding="utf-8")
        for propriete in sorted(proprietes):
            variable = re.sub(r"[.-]", "_", propriete).upper()
            with self.subTest(propriete):
                self.assertIn(f"{variable}=/var/lib/kex/", dockerfile)


if __name__ == "__main__":
    unittest.main()
