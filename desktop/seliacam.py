"""Keep older receiver launch scripts working after the rename."""
import runpy

if __name__ == "__main__":
    runpy.run_module("lensvia", run_name="__main__")
