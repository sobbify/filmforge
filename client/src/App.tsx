import { Toaster } from "@/components/ui/sonner";
import { TooltipProvider } from "@/components/ui/tooltip";
import ErrorBoundary from "./components/ErrorBoundary";
import { ThemeProvider } from "./contexts/ThemeContext";
import Home from "./pages/Home";
import "./index.css";

export default function App() {
  return <ThemeProvider switchable><ErrorBoundary><TooltipProvider><Toaster /><Home /></TooltipProvider></ErrorBoundary></ThemeProvider>;
}
